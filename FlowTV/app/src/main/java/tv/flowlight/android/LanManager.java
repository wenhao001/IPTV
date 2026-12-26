package tv.flowlight.android;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Supplier;

final class LanManager implements AutoCloseable {
    private final ServerSocket server = new ServerSocket();
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(3,3,0,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(6));
    private final String nonce = UUID.randomUUID().toString();
    private final String page;
    private final Function<String,String> api;
    private final Supplier<String> password;
    private int failures;
    private long retry;
    LanManager(String html, Supplier<String> password, Function<String,String> api) throws IOException {
        this.password=password;
        this.api=api;
        page=html.replace("__NONCE__",nonce);
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress("0.0.0.0",18080));
        new Thread(this::listen,"FlowTV-LAN").start();
    }
    private static boolean localNetwork(NetworkInterface net)throws SocketException{
        return net!=null && net.isUp() && !net.isLoopback() && !net.isPointToPoint()
            && !net.getName().matches("(tun|tap|wg|ppp|ipsec|rmnet).*");
    }
    static String address() {
        try {
            for(NetworkInterface net:Collections.list(NetworkInterface.getNetworkInterfaces()))
                if(localNetwork(net))
                    for(InetAddress ip:Collections.list(net.getInetAddresses()))
                        if(ip instanceof Inet4Address && ip.isSiteLocalAddress())
                            return "http://"+ip.getHostAddress()+":18080/";
        } catch(IOException ignored) {}
        return "请连接家庭局域网";
    }
    private void listen() {
        try {
            while(!server.isClosed()){
                Socket socket=server.accept();
                try { pool.execute(()->serve(socket)); }
                catch(RejectedExecutionException e){socket.close();}
            }
        } catch(IOException ignored) { close(); }
    }
    public void close(){
        try {server.close();} catch(IOException ignored){}
        pool.shutdown();
    }
    private synchronized int authenticate(String code){
        long now=System.nanoTime();
        if(failures>=5 && now-retry<0) return 429;
        if(password.get().equals(code)){failures=0;return 200;}
        if(++failures>=5)retry=now+TimeUnit.SECONDS.toNanos(30);
        return 401;
    }
    private void serve(Socket socket){
        try(Socket client=socket){
            if(!client.getInetAddress().isSiteLocalAddress() || !client.getLocalAddress().isSiteLocalAddress()) return;
            if(!localNetwork(NetworkInterface.getByInetAddress(client.getLocalAddress())))return;
            client.setSoTimeout(4000);
            InputStream in=new BufferedInputStream(client.getInputStream());
            OutputStream out=client.getOutputStream();
            StringBuilder buf=new StringBuilder();
            long start=System.nanoTime();
            while(buf.length()<16384){
                int c=in.read();
                if(c<0 || System.nanoTime()-start>5_000_000_000L)return;
                buf.append((char)c);
                if(c==10 && buf.length()>=4 && buf.substring(buf.length()-4).equals("\r\n\r\n"))break;
            }
            if(buf.length()>=16384)return;
            String[] lines=buf.toString().split("\r\n");
            Map<String,String> h=new HashMap<>();
            for(int i=1;i<lines.length;i++){
                int colon=lines[i].indexOf(':');
                if(colon<1)return;
                String key=lines[i].substring(0,colon).toLowerCase(Locale.ROOT);
                if(h.put(key,lines[i].substring(colon+1).trim())!=null &&
                    Arrays.asList("host","content-length","origin").contains(key))return;
            }
            String host=client.getLocalAddress().getHostAddress()+":18080";
            if(!host.equals(h.get("host")) || h.containsKey("transfer-encoding")){
                reply(out,403,"{}");return;
            }
            if(lines[0].equals("GET / HTTP/1.1")){reply(out,200,page);return;}
            if(!lines[0].equals("POST /api HTTP/1.1") || !nonce.equals(h.get("x-flow")) ||
                !("http://"+host).equals(h.get("origin"))){
                reply(out,403,"{\"error\":\"请刷新网页后重试\"}");return;
            }
            int length=Integer.parseInt(h.get("content-length"));
            if(length<1 || length>524288){reply(out,413,"{\"error\":\"请分批提交，每批不超过 512 KB\"}");return;}
            byte[] body=new byte[length];
            for(int pos=0;pos<length;){
                int n=in.read(body,pos,length-pos);
                if(n<0 || System.nanoTime()-start>10_000_000_000L)return;
                pos+=n;
            }
            int status=authenticate(h.get("x-password"));
            if(status!=200){
                reply(out,status,status==429?"{\"error\":\"尝试过多，请 30 秒后重试\"}":"{\"error\":\"管理密码错误\"}");
                return;
            }
            reply(out,200,api.apply(new String(body,StandardCharsets.UTF_8)));
        } catch(IOException | IllegalArgumentException ignored){}
    }
    private void reply(OutputStream out,int code,String value)throws IOException{
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
        String headers="HTTP/1.1 "+code+(code==200?" OK":" Error")+"\r\nConnection: close\r\nCache-Control: no-store\r\n"+
            "Content-Security-Policy: default-src 'none'; connect-src 'self'; style-src 'unsafe-inline'; script-src 'nonce-"+nonce+"'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n"+
            "Content-Type: "+(value==page?"text/html":"application/json")+"; charset=utf-8\r\nContent-Length: "+bytes.length+"\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
    }
}
