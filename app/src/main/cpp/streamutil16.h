#ifndef STARFORGE_STREAMUTIL16_H
#define STARFORGE_STREAMUTIL16_H

#include <fcntl.h>
#include <unistd.h>

#include <string>
#include <vector>

#ifdef __ANDROID__
#include <dlfcn.h>
#endif

namespace starforge {

// Advise Linux that a completed input or output file is unlikely to be read
// again soon. For newly written outputs, sync through a writable descriptor
// before asking the kernel to discard clean page-cache pages.
inline void dropFileCache(const std::string& path, bool flushDirty = false) {
    if (path.empty()) return;
    const int flags = (flushDirty ? O_RDWR : O_RDONLY) | O_CLOEXEC;
    const int fd = ::open(path.c_str(), flags);
    if (fd < 0) return;
    if (flushDirty && ::fdatasync(fd) != 0) {
        ::close(fd);
        return;
    }
    (void)::posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED);
    ::close(fd);
}

inline void dropFileCaches(const std::vector<std::string>& paths) {
    for (const auto& path : paths) dropFileCache(path, false);
}

// Android bionic exposes M_PURGE on supported versions. Resolve mallopt at
// runtime so the app's minimum API level does not require the newer symbol.
inline void releaseFreedMemory() {
#ifdef __ANDROID__
    using MalloptFn = int (*)(int, int);
    static const MalloptFn malloptFn =
        reinterpret_cast<MalloptFn>(::dlsym(RTLD_DEFAULT, "mallopt"));
    constexpr int kMPurge = -101;
    if (malloptFn) (void)malloptFn(kMPurge, 0);
#endif
}

}  // namespace starforge

#endif
