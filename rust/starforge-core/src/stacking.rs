//! 16-bit RGB frame integration. Methods: 0 Average, 1 Median,
//! 2 MAD Sigma Clipping, 3 Kappa-Sigma, 4 Median Kappa-Sigma.
use std::thread;
pub const METHOD_MAX:i32=4;
const PARALLEL_MIN_PIXELS:usize=32_768;
const MAX_WORKERS:usize=4;

fn median_twice<T:Copy+Ord+Into<u64>>(v:&mut [T])->u64{
 if v.is_empty(){return 0} let n=v.len();let mid=n/2;
 let (lo,m,_)=v.select_nth_unstable(mid);let hi=(*m).into();
 if n%2==1{hi*2}else{lo.iter().copied().max().map(Into::into).unwrap_or(0)+hi}
}
fn average(v:&[u16])->f64{if v.is_empty(){0.0}else{v.iter().map(|&x|u64::from(x)).sum::<u64>() as f64/v.len() as f64}}
fn refill(dst:&mut Vec<u16>,src:&[u16]){dst.clear();dst.extend_from_slice(src)}
fn kappa(v:&[u16],w:&mut Vec<u16>,f:&mut Vec<u16>)->f64{
 if v.len()<3{return average(v)} refill(w,v);
 for _ in 0..5{if w.len()<3{break}let mean=average(w);let sigma=(w.iter().map(|&x|{let d=f64::from(x)-mean;d*d}).sum::<f64>()/w.len() as f64).sqrt();
 if !sigma.is_finite()||sigma<=0.0{break}f.clear();f.extend(w.iter().copied().filter(|&x|(f64::from(x)-mean).abs()<=2.5*sigma));
 if f.len()<2||f.len()==w.len(){break}refill(w,f)} average(w)
}
fn mad_sigma(v:&[u16],w:&mut Vec<u16>,dev:&mut Vec<u32>,f:&mut Vec<u16>)->f64{
 if v.len()<3{return average(v)}refill(w,v);
 for _ in 0..3{if w.len()<3{break}let c2=median_twice(w);dev.clear();dev.extend(w.iter().map(|&x|{let x2=u64::from(x)*2;x2.abs_diff(c2) as u32}));
 let mad4=median_twice(dev);f.clear();
 if mad4==0{f.extend(w.iter().copied().filter(|&x|(u64::from(x)*2).abs_diff(c2)<=4));if f.is_empty(){return c2 as f64*0.5}refill(w,f);break}
 let threshold=3.7065*mad4 as f64*0.5;f.extend(w.iter().copied().filter(|&x|((u64::from(x)*2).abs_diff(c2) as f64)<=threshold));
 if f.is_empty(){return c2 as f64*0.5}if f.len()==w.len(){break}refill(w,f)}average(w)
}
fn median_kappa(v:&[u16],w:&mut Vec<u16>,dev:&mut Vec<u32>,f:&mut Vec<u16>)->f64{
 if v.len()<3{return average(v)}refill(w,v);
 for _ in 0..5{if w.len()<3{break}let center=median_twice(w) as f64*0.5;dev.clear();dev.extend(w.iter().map(|&x|((f64::from(x)-center).abs()*2.0).round() as u32));
 let mad=median_twice(dev) as f64*0.25;let sigma=1.4826*mad;let limit=if sigma>0.0{2.5*sigma}else{2.0};
 f.clear();f.extend(w.iter().copied().filter(|&x|(f64::from(x)-center).abs()<=limit));if f.len()<2||f.len()==w.len(){break}refill(w,f)}average(w)
}
#[derive(Default)]struct Scratch{samples:Vec<u16>,work:Vec<u16>,filtered:Vec<u16>,deviations:Vec<u32>}
impl Scratch{fn new(n:usize)->Self{Self{samples:Vec::with_capacity(n),work:Vec::with_capacity(n),filtered:Vec::with_capacity(n),deviations:Vec::with_capacity(n)}}
 fn robust(&mut self,m:i32)->f64{match m{2=>mad_sigma(&self.samples,&mut self.work,&mut self.deviations,&mut self.filtered),3=>kappa(&self.samples,&mut self.work,&mut self.filtered),_=>median_kappa(&self.samples,&mut self.work,&mut self.deviations,&mut self.filtered)}}}
fn workers(p:usize)->usize{p.min(thread::available_parallelism().map(|n|n.get()).unwrap_or(2).min(MAX_WORKERS).max(1))}
fn parallel<F:Fn(usize,&mut [u16])+Sync>(pixels:usize,out:&mut [u16],f:F){
 let n=workers(pixels);if n<=1||pixels<PARALLEL_MIN_PIXELS{f(0,out);return}
 let chunk=pixels.div_ceil(n);thread::scope(|s|{for (i,c) in out.chunks_mut(chunk*3).enumerate(){let f=&f;s.spawn(move||f(i*chunk,c));}});
}
pub fn stack_rgb16(frames:&[&[u16]],masks:Option<&[&[u8]]>,pixels:usize,method:i32,out:&mut [u16])->bool{
 let Some(len)=pixels.checked_mul(3) else{return false};
 if frames.len()<2||pixels==0||!(0..=METHOD_MAX).contains(&method)||out.len()<len||frames.iter().any(|f|f.len()<len){return false}
 if let Some(ms)=masks{if ms.len()!=frames.len()||ms.iter().any(|m|m.len()<pixels){return false}}
 let out=&mut out[..len];match masks{None=>unmasked(frames,pixels,method,out),Some(ms)=>masked(frames,ms,pixels,method,out)}true
}
fn unmasked(frames:&[&[u16]],pixels:usize,method:i32,out:&mut [u16]){
 let n=frames.len();parallel(pixels,out,|first,chunk|{let mut s=Scratch::new(n);
 for (local,px) in chunk.chunks_exact_mut(3).enumerate(){let base=(first+local)*3;for (ch,dst) in px.iter_mut().enumerate(){let i=base+ch;
 if method==0{let sum=frames.iter().map(|f|u64::from(f[i])).sum::<u64>();*dst=((sum+n as u64/2)/n as u64) as u16;continue}
 s.samples.clear();s.samples.extend(frames.iter().map(|f|f[i]));
 if method==1{let mid=n/2;let(lo,m,_)=s.samples.select_nth_unstable(mid);let mut val=u32::from(*m);if n%2==0{val=(lo.iter().copied().max().map_or(0,u32::from)+val+1)/2}*dst=val as u16}else{*dst=s.robust(method).clamp(0.0,65535.0).round() as u16}
 }}})
}
fn masked(frames:&[&[u16]],masks:&[&[u8]],pixels:usize,method:i32,out:&mut [u16]){
 let n=frames.len();parallel(pixels,out,|first,chunk|{let mut s=Scratch::new(n);
 for (local,px) in chunk.chunks_exact_mut(3).enumerate(){let p=first+local;if !masks.iter().any(|m|m[p]!=0){px.fill(0);continue}
 for (ch,dst) in px.iter_mut().enumerate(){s.samples.clear();for (f,m) in frames.iter().zip(masks){if m[p]!=0{s.samples.push(f[p*3+ch])}}
 let value=match method{0=>average(&s.samples),1=>median_twice(&mut s.samples) as f64*0.5,_=>s.robust(method)};
 *dst=value.clamp(0.0,65535.0).round() as u16;
 }}})
}


#[cfg(test)]
mod tests {
 use super::*;

 fn rgb_frames(values:&[u16])->Vec<Vec<u16>> {
  values.iter().map(|&v|vec![v,v,v]).collect()
 }

 #[test]
 fn robust_methods_reject_single_cosmic_ray_outlier() {
  let frames=rgb_frames(&[1000,1002,998,1001,999,1003,997,50000]);
  let refs:Vec<&[u16]>=frames.iter().map(Vec::as_slice).collect();
  for method in [2,3,4] {
   let mut out=[0u16;3];
   assert!(stack_rgb16(&refs,None,1,method,&mut out));
   assert!(out.iter().all(|&v|v<1100),
     "method {method} failed to reject cosmic-ray outlier: {out:?}");
  }
 }

 #[test]
 fn average_and_median_have_expected_linear_results() {
  let frames=rgb_frames(&[100,200,300,400]);
  let refs:Vec<&[u16]>=frames.iter().map(Vec::as_slice).collect();
  let mut out=[0u16;3];
  assert!(stack_rgb16(&refs,None,1,0,&mut out));
  assert_eq!(out,[250;3]);
  assert!(stack_rgb16(&refs,None,1,1,&mut out));
  assert_eq!(out,[250;3]);
 }

 #[test]
 fn masked_integration_ignores_rejected_frames_and_zeroes_uncovered_pixels() {
  let frames=vec![
   vec![100u16,100,100, 100,100,100],
   vec![200u16,200,200, 200,200,200],
   vec![60000u16,60000,60000, 60000,60000,60000],
  ];
  let masks=vec![vec![1u8,0],vec![1u8,0],vec![0u8,0]];
  let refs:Vec<&[u16]>=frames.iter().map(Vec::as_slice).collect();
  let mask_refs:Vec<&[u8]>=masks.iter().map(Vec::as_slice).collect();
  let mut out=[0u16;6];
  assert!(stack_rgb16(&refs,Some(&mask_refs),2,0,&mut out));
  assert_eq!(out,[150,150,150,0,0,0]);
 }

 #[test]
 fn invalid_frame_count_method_and_lengths_are_rejected() {
  let one=[1u16,2,3];
  let mut out=[0u16;3];
  assert!(!stack_rgb16(&[&one],None,1,0,&mut out));
  assert!(!stack_rgb16(&[&one,&one],None,1,99,&mut out));
  assert!(!stack_rgb16(&[&one,&one[..2]],None,1,0,&mut out));
 }
}
