package com.alyssis.meshfiles.shizuku;

import android.os.ParcelFileDescriptor;

interface IShizukuFileService {
    void destroy() = 16777114;
    String listDir(String absPath, boolean includeHidden) = 1;
    boolean mkdir(String absPath) = 2;
    boolean rename(String fromAbs, String toAbs) = 3;
    boolean copy(String fromAbs, String toAbs) = 4;
    boolean deletePath(String absPath) = 5;
    boolean copyToFd(String srcAbs, in ParcelFileDescriptor dstFd) = 6;
    boolean copyFromFd(in ParcelFileDescriptor srcFd, String dstAbs) = 7;
    long dirSize(String absPath) = 8;
}
