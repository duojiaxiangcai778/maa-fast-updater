package com.jinjin.maafast;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Run live on Android with the "live" argument, otherwise use isolated HTTP fixtures. */
public final class AndroidReleaseTest {
    static String mode="403";
    static final String SHA="sha256:9503a33fc7aea83f0e80e403fb40686de933e1f002d693804db45cc2b6005237";
    static final String NAME="MaaMeow-v0.30.2-arm64-v8a.apk";
    static final String BASE="https://github.com/Aliothmoon/MAA-Meow/releases/";
    static void verify(Release r) {
        if(!NAME.equals(r.assetName)||!SHA.equals(r.digest)||!"0.30.2".equals(r.version))
            throw new AssertionError("Unexpected release");
    }
    public static void main(String[] args) throws Exception {
        Target t=Target.all()[0];
        if(args.length>0){
            Release r=Net.fetchLatest(t,"");
            verify(r);
            System.out.println("LIVE MAA "+r.version+" verified, size="+r.size);
            verify(Net.fromPage(t,Net.SYSTEM));
            System.out.println("LIVE official page verified");
            return;
        }
        URL.setURLStreamHandlerFactory(proto -> !"https".equals(proto)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL url,Proxy p){return openConnection(url);}
            protected URLConnection openConnection(URL url){
                return new HttpURLConnection(url){
                    public boolean usingProxy(){return false;}
                    public void connect(){}
                    public void disconnect(){}
                    public int getResponseCode() throws IOException {
                        if(url.getHost().equals("api.github.com")){
                            if(mode.equals("timeout"))throw new SocketTimeoutException();
                            return Integer.parseInt(mode);
                        }
                        return url.getPath().endsWith("/latest")?302:200;
                    }
                    public String getHeaderField(String key){return mode.equals("401")?"https://invalid.test/tag/v0.30.2":BASE+"tag/v0.30.2";}
                    public InputStream getInputStream(){
                        String row="<li><a href=\"/Aliothmoon/MAA-Meow/releases/download/v0.30.2/"+NAME+"\">apk</a>"+SHA+"</li>";
                        return new ByteArrayInputStream(row.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
        for(String code:new String[]{"403","429","503","timeout"}){
            mode=code;verify(Net.fetchLatest(t,"")); System.out.println("PASS "+mode);
        }
        mode="401";
        try{Net.fetchLatest(t,"");throw new AssertionError("redirect accepted");}catch(IOException expected){}
        try{Net.pageAsset(t,"v0.30.2","<li>no digest</li>");throw new AssertionError();}catch(IOException expected){}
        System.out.println("PASS foreign redirect and missing digest rejected");
    }
}
