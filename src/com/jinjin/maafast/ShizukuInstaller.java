package com.jinjin.maafast;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import java.io.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import rikka.shizuku.Shizuku;

/** A short-lived Shizuku user service. Only a verified APK descriptor crosses IPC. */
public final class ShizukuInstaller extends Binder {
    private static final String TAG = "com.jinjin.maafast.INSTALL";
    private static final int INSTALL = IBinder.FIRST_CALL_TRANSACTION;
    public ShizukuInstaller() { }
    public static boolean ready() {
        try { return Shizuku.pingBinder() && Shizuku.getVersion() >= 11
                && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; }
        catch (Throwable ignored) { return false; }
    }
    public static String status() {
        try {
            if (!Shizuku.pingBinder()) return "未连接，请先启动 Shizuku";
            if (Shizuku.getVersion() < 11) return "请升级 Shizuku";
            if (!ready()) return "已连接，尚未授权";
            return Shizuku.getUid() == 0 ? "已授权 · Root 服务" : "已授权 · ADB 服务";
        } catch (Throwable e) { return "当前不可用"; }
    }
    private static final class Link implements ServiceConnection {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile IBinder binder;
        public void onServiceConnected(ComponentName name, IBinder b) { binder=b; latch.countDown(); }
        public void onServiceDisconnected(ComponentName name) { binder=null; latch.countDown(); }
    }
    public static void install(Context ctx, File apk, String pkg) throws Exception {
        if (!ready()) throw new IOException("Shizuku 尚未授权");
        Link link=new Link();
        Shizuku.UserServiceArgs args=new Shizuku.UserServiceArgs(new ComponentName(ctx,ShizukuInstaller.class))
                .daemon(false).processNameSuffix("installer").debuggable(false).version(6);
        Parcel req=Parcel.obtain(), reply=Parcel.obtain();
        try (ParcelFileDescriptor fd=ParcelFileDescriptor.open(apk,ParcelFileDescriptor.MODE_READ_ONLY)) {
            Shizuku.bindUserService(args,link);
            if(!link.latch.await(18,TimeUnit.SECONDS) || link.binder==null) throw new IOException("连接 Shizuku 安装服务超时");
            req.writeInterfaceToken(TAG);
            req.writeString(pkg);
            req.writeFileDescriptor(fd.getFileDescriptor());
            if(!link.binder.transact(INSTALL,req,reply,0)) throw new IOException("安装服务未响应");
            reply.readException();
            String error=reply.readString();
            if(error!=null) throw new IOException(error);
        } finally {
            try { Shizuku.unbindUserService(args,link,true); } catch (Throwable ignored) { }
            reply.recycle(); req.recycle();
        }
    }
    private static String output(Process p) throws IOException {
        StringBuilder b=new StringBuilder();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream(),"UTF-8"))){
            String s;
            while((s=r.readLine())!=null) if(b.length()<2048) b.append(s).append('\n');
        }
        return b.toString().trim();
    }
    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if(code==16777114) { android.os.Process.killProcess(android.os.Process.myPid()); return true; }
        if(code!=INSTALL) return super.onTransact(code,data,reply,flags);
        data.enforceInterface(TAG);
        String target=data.readString();
        if(!"com.aliothmoon.maameow".equals(target) && !"com.aliothmoon.maafw.maaend".equals(target))
            throw new SecurityException("不支持的应用");
        int uid=Binder.getCallingUid();
        String err=null;
        try(ParcelFileDescriptor fd=data.readFileDescriptor()) {
            if(uid<10000 || fd==null || fd.getStatSize()<=0 || fd.getStatSize()>1500000000L) throw new IOException("安装文件无效");
            Process q=new ProcessBuilder("/system/bin/cmd","package","list","packages","--uid",String.valueOf(uid)).redirectErrorStream(true).start();
            String caller=output(q);
            if(q.waitFor()!=0 || !caller.matches("(?s).*package:com\\.jinjin\\.maafast(?:\\s.*|$)")) throw new SecurityException("请求来源无效");
            long size=fd.getStatSize();
            Process p=new ProcessBuilder("/system/bin/pm","install","-r","--user",String.valueOf(uid/100000),"-S",String.valueOf(size),"-").redirectErrorStream(true).start();
            try {
                try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd); OutputStream out=p.getOutputStream()){
                    byte[] buf=new byte[65536]; int n;long count=0;
                    while((n=in.read(buf))!=-1){ out.write(buf,0,n);count+=n; }
                    if(count!=size) throw new IOException("安装包长度已变化");
                }
                String msg=output(p);
                if(p.waitFor()!=0 || !msg.contains("Success")) err="Shizuku 安装未完成 "+msg;
            } finally { p.destroy(); }
        } catch(Exception ex) {err=ex.getMessage()==null?"Shizuku 安装失败":ex.getMessage();}
        reply.writeNoException();reply.writeString(err);return true;
    }
}
