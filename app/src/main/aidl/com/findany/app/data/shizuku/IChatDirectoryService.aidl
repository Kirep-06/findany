package com.findany.app.data.shizuku;

import android.os.ParcelFileDescriptor;

interface IChatDirectoryService {
    // Closing the returned read descriptor cancels the scan.
    ParcelFileDescriptor scan(boolean scanAllAppData, in List<String> relativeRoots, in List<String> ignoredDirectories) = 0;
    @nullable ParcelFileDescriptor openRead(String path, boolean scanAllAppData, in List<String> relativeRoots, in List<String> ignoredDirectories) = 1;
    oneway void destroy() = 16777114;
}
