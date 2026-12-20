package com.jinjin.maafast;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;

/** Read-only, per-URI grants to Android's package installer. */
public final class ApkProvider extends ContentProvider {
    @Override public boolean onCreate(){return true;}
    private File resolve(Uri uri) throws FileNotFoundException {
        if(uri.getPathSegments().size()!=1 || !uri.getLastPathSegment().matches("[A-Za-z0-9_.+-]+[.]apk"))
            throw new FileNotFoundException("Invalid package name");
        File root=new File(getContext().getCacheDir(),"verified-apks");
        File apk=new File(root,uri.getLastPathSegment());
        try {
            if(!apk.isFile() || !apk.getCanonicalFile().getParentFile().equals(root.getCanonicalFile())) throw new IOException();
        } catch(IOException ex){throw new FileNotFoundException("Package missing");}
        return apk;
    }
    @Override public String getType(Uri u){return "application/vnd.android.package-archive";}
    @Override public ParcelFileDescriptor openFile(Uri u,String mode) throws FileNotFoundException {
        if(!"r".equals(mode))throw new FileNotFoundException("Read only");
        return ParcelFileDescriptor.open(resolve(u),ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Cursor query(Uri u,String[] columns,String selection,String[] args,String sort){
        try {
            File f=resolve(u);
            if(columns==null)columns=new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
            MatrixCursor result=new MatrixCursor(columns,1);
            MatrixCursor.RowBuilder row=result.newRow();
            for(String c:columns){
                if(OpenableColumns.DISPLAY_NAME.equals(c))row.add(f.getName());
                else if(OpenableColumns.SIZE.equals(c))row.add(f.length());
                else row.add(null);
            }
            return result;
        }catch(FileNotFoundException e){return null;}
    }
    @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
    @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
}
