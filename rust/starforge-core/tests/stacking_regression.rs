use starforge_core::stacking::stack_rgb16;
fn run(frames:&[Vec<u16>],pixels:usize,method:i32)->Option<Vec<u16>>{
 let refs:Vec<&[u16]>=frames.iter().map(|f|f.as_slice()).collect();let mut out=vec![0;pixels*3];
 stack_rgb16(&refs,None,pixels,method,&mut out).then_some(out)
}
#[test]fn methods_and_outlier_rejection(){
 let f=vec![vec![1000,2000,3000];4].into_iter().chain([vec![5000,6000,7000]]).collect::<Vec<_>>();
 assert_eq!(run(&f,1,0).unwrap(),[1800,2800,3800]);assert_eq!(run(&f,1,1).unwrap(),[1000,2000,3000]);assert_eq!(run(&f,1,2).unwrap(),[1000,2000,3000]);assert_eq!(run(&f,1,3).unwrap(),[1800,2800,3800]);
 let mut hot=vec![vec![1234,400,900];5];hot[0][0]=65535;assert_eq!(run(&hot,1,2).unwrap(),[1234,400,900]);
}
#[test]fn mask_ignores_invalid_warp_pixels(){
 let f=vec![vec![1000,2000,3000,4000,5000,6000],vec![3000,4000,5000,6000,7000,8000],vec![50000,50000,50000,8000,9000,10000]];
 let refs:Vec<&[u16]>=f.iter().map(|x|x.as_slice()).collect();let masks=vec![&[255u8,0][..],&[255,255][..],&[0,255][..]];let mut out=[0u16;6];
 assert!(stack_rgb16(&refs,Some(&masks),2,0,&mut out));assert_eq!(out,[2000,3000,4000,7000,8000,9000]);
}
#[test]fn stress_100_and_1000_frames(){
 for (n,p) in [(100usize,32768usize),(1000,2048)]{
 let frames=(0..n).map(|f|(0..p*3).map(|i|if f==n-1&&i%3==0{50000}else{1200+(f%5) as u16}).collect::<Vec<u16>>()).collect::<Vec<_>>();
 for m in 1..=4{let out=run(&frames,p,m).unwrap();assert!(out.iter().all(|&v|(1190..=1210).contains(&v)),"frames={n} method={m}");}
 }
}
#[test]fn invalid_arguments_rejected(){
 let f=vec![vec![1u16,2,3],vec![4,5,6]];assert!(run(&f,1,-1).is_none());assert!(run(&f,1,5).is_none());assert!(run(&f,0,0).is_none());assert!(run(&f[..1],1,0).is_none());
}

#[test]
fn stress_2000_frames_all_five_methods() {
    let frames = (0..2000usize)
        .map(|frame| {
            (0..512usize * 3)
                .map(|sample| {
                    if frame == 1999 && sample % 3 == 0 {
                        50_000
                    } else {
                        1200 + (frame % 5) as u16
                    }
                })
                .collect::<Vec<u16>>()
        })
        .collect::<Vec<_>>();
    let refs: Vec<&[u16]> = frames.iter().map(|frame| frame.as_slice()).collect();
    let mut output = vec![0u16; 512 * 3];
    for method in 0..=4 {
        assert!(stack_rgb16(&refs, None, 512, method, &mut output),
            "Rust integration rejected 2,000 frames for method {method}");
        for (sample, &value) in output.iter().enumerate() {
            if method == 0 {
                assert!((1200..=1300).contains(&value), "average out of range at {sample}: {value}");
            } else {
                assert!((1198..=1204).contains(&value),
                    "robust result out of range at {sample}, method {method}: {value}");
            }
        }
    }
}

#[test]
fn faint_registered_stars_survive_small_and_quantized_stacks() {
    let three = vec![vec![100,100,100], vec![100,100,100], vec![112,112,112]];
    for method in [2,4] {
        assert_eq!(run(&three,1,method).unwrap(), [104,104,104]);
    }
    let five = vec![
        vec![100,100,100], vec![100,100,100], vec![108,108,108],
        vec![112,112,112], vec![100,100,100]
    ];
    for method in [2,4] {
        let result=run(&five,1,method).unwrap();
        assert!((101..=104).contains(&result[0]), "faint signal lost: {:?}", result);
    }
}
