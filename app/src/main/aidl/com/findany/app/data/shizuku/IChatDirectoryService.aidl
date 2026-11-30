package com.findany.app.data.shizuku;

import android.os.ParcelFileDescriptor;

interface IChatDirectoryService {
    ParcelFileDescriptor scan(int rootIndex) = 0;
    @nullable ParcelFileDescriptor openRead(String path) = 1;
    oneway void destroy() = 16777114;
}
