package ogccffa.sentinel;

import ac.boar.anticheat.BoarLogger;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.YearMonth;
import java.util.*;
import java.util.zip.GZIPInputStream;

/**
 * The approximate ping to expect from an address, using the free DB-IP Lite databases (db-ip.com, CC BY 4.0).
 * They are downloaded and searched here, so no player address is sent anywhere. Nothing about a player's
 * location leaves this class except the expected ping.
 */
final class ogccffa_Places {
    record Point(double lat,double lon){
        double km(Point o){
            double a=Math.toRadians(lat),b=Math.toRadians(o.lat),d=Math.toRadians(o.lon-lon);
            return 6371*Math.acos(Math.clamp(Math.sin(a)*Math.sin(b)+Math.cos(a)*Math.cos(b)*Math.cos(d),-1,1));
        }
    }
    private static final int ENTRY=8,NOWHERE=Short.MIN_VALUE;
    private static final String URL="https://download.db-ip.com/free/dbip-%s-lite-%s.csv.gz";
    private static final java.util.regex.Pattern SATELLITE=java.util.regex.Pattern.compile("hughes|viasat|satellite|eutelsat|inmarsat|telesat|gilat|sky ?muster",java.util.regex.Pattern.CASE_INSENSITIVE);
    private final Path cities,satellites;
    private final BoarLogger log;
    private volatile ByteBuffer index; // sorted entries: first address (4 bytes), latitude and longitude in hundredths (2 bytes each)
    private volatile ogccffa_Vpn.Ranges slow=ogccffa_Vpn.Ranges.EMPTY;
    private long retry;
    ogccffa_Places(Path folder,BoarLogger log)throws IOException{
        Files.createDirectories(folder);cities=folder.resolve("cities.bin");satellites=folder.resolve("satellite.txt");this.log=log;
        load();
    }
    private void load()throws IOException{
        if(Files.isRegularFile(cities)&&Files.size(cities)%ENTRY==0&&Files.size(cities)>0){
            // Outside the Java heap, which stays free for the game.
            var data=ByteBuffer.allocateDirect((int)Files.size(cities));
            try(var in=Files.newByteChannel(cities)){while(data.hasRemaining()&&in.read(data)>=0);}
            index=data.flip();
        }
        if(Files.isRegularFile(satellites))slow=ogccffa_Vpn.ranges(Files.readString(satellites));
    }
    /** Downloads a new edition when the current one is over a month old. Slow: never call it on a player's thread. */
    void update(){
        long now=System.currentTimeMillis();
        try{
            if(now<retry||index!=null&&now-Files.getLastModifiedTime(cities).toMillis()<32L*86_400_000L)return;
            retry=now+6*3_600_000L;
            var month=YearMonth.now(java.time.ZoneOffset.UTC);
            try{fetch(month);}catch(FileNotFoundException notYet){fetch(month.minusMonths(1));}
            load();
            log.info("Location database updated: "+index.limit()/ENTRY+" ranges");
        }catch(Exception e){log.warn("Could not update the location database"+(index==null?", so ping is not compared with distance":"")+": "+e);}
    }
    private void fetch(YearMonth month)throws IOException{
        Path next=cities.resolveSibling("cities.next");
        try(var in=open("asn",month)){Files.writeString(satellites,satellites(in));}
        try(var in=open("city",month);var out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(next)))){
            int entries=compile(in,out);out.flush();
            if(entries<100_000)throw new IOException("only "+entries+" ranges");
        }
        Files.move(next,cities,StandardCopyOption.REPLACE_EXISTING);
    }
    private static BufferedReader open(String kind,YearMonth month)throws IOException{
        var connection=(HttpURLConnection)URI.create(URL.formatted(kind,month)).toURL().openConnection();
        connection.setRequestProperty("User-Agent","vpn-list-updater");connection.setConnectTimeout(10_000);connection.setReadTimeout(30_000);
        if(connection.getResponseCode()!=200)throw new FileNotFoundException("HTTP "+connection.getResponseCode());
        return new BufferedReader(new InputStreamReader(new GZIPInputStream(connection.getInputStream(),1<<16),StandardCharsets.UTF_8),1<<16);
    }
    /** first,last,continent,country,state,city,latitude,longitude. The city may contain commas; IPv6 comes after IPv4. */
    static int compile(BufferedReader in,DataOutputStream out)throws IOException{
        int entries=0,lat=NOWHERE,lon=NOWHERE;long expected=-1;
        for(String line;(line=in.readLine())!=null;){
            int one=line.indexOf(','),two=line.indexOf(',',one+1),last=line.lastIndexOf(','),before=line.lastIndexOf(',',last-1);
            if(two<0||before<=two)continue;
            if(line.lastIndexOf(':',one)>=0)break;
            long from=ogccffa_Vpn.address(line.substring(0,one)),to=ogccffa_Vpn.address(line.substring(one+1,two));
            int a,b;
            try{a=(int)Math.round(Double.parseDouble(line.substring(before+1,last))*100);b=(int)Math.round(Double.parseDouble(line.substring(last+1))*100);}catch(NumberFormatException e){a=b=NOWHERE;}
            if(from<0||to<from||Math.abs(a)>9000||Math.abs(b)>18000)continue;
            if(from!=expected&&expected>=0&&lat!=NOWHERE){write(out,expected,NOWHERE,NOWHERE);entries++;lat=lon=NOWHERE;}
            if(a!=lat||b!=lon){write(out,from,a,b);entries++;lat=a;lon=b;}
            expected=to+1;
        }
        if(expected>0&&expected<1L<<32){write(out,expected,NOWHERE,NOWHERE);entries++;}
        return entries;
    }
    private static void write(DataOutputStream out,long from,int lat,int lon)throws IOException{out.writeInt((int)from);out.writeShort(lat);out.writeShort(lon);}
    /** Internet through a distant satellite really is this slow. */
    static String satellites(BufferedReader in)throws IOException{
        var result=new StringBuilder();
        for(String line;(line=in.readLine())!=null;){
            String[] parts=line.split(",",4);
            if(parts.length<4)continue;
            if(parts[0].indexOf(':')>=0)break;
            if(!SATELLITE.matcher(parts[3]).find())continue;
            long from=ogccffa_Vpn.address(parts[0]),to=ogccffa_Vpn.address(parts[1]);
            while(from>=0&&from<=to){
                int bits=32;while(bits>8&&(from&(1L<<(33-bits))-1)==0&&from+(1L<<(33-bits))-1<=to)bits--;
                result.append(from>>24).append('.').append(from>>16&255).append('.').append(from>>8&255).append('.').append(from&255).append('/').append(bits).append('\n');
                from+=1L<<(32-bits);
            }
        }
        return result.toString();
    }
    Point find(InetAddress address){
        ByteBuffer data=index;long ip=ogccffa_Vpn.address(address.getHostAddress());
        if(data==null||ip<0)return null;
        int low=0,high=data.limit()/ENTRY-1;
        while(low<=high){int mid=(low+high)>>>1;if(Integer.toUnsignedLong(data.getInt(mid*ENTRY))<=ip)low=mid+1;else high=mid-1;}
        if(high<0)return null;
        short lat=data.getShort(high*ENTRY+4),lon=data.getShort(high*ENTRY+6);
        return lat==NOWHERE?null:new Point(lat/100d,lon/100d);
    }
    boolean satellite(InetAddress address){long ip=ogccffa_Vpn.address(address.getHostAddress());return ip>=0&&slow.contains(ip);}
    /** This computer's own public address: a VPS has one, a home PC does not. */
    static InetAddress own(){
        try{
            for(var network:Collections.list(NetworkInterface.getNetworkInterfaces()))if(network.isUp()&&!network.isLoopback())
                for(var address:Collections.list(network.getInetAddresses()))if(address instanceof Inet4Address&&isPublic(address))return address;
        }catch(SocketException ignored){}
        return null;
    }
    static boolean isPublic(InetAddress address){return ogccffa_Vpn.isPublic(ogccffa_Vpn.address(address.getHostAddress()));}
    /** Usual ping between two places: about 15 ms, 2 ms for every 100 km, and 25 ms for a home connection. */
    static double expected(double km){return 40+km*.02;}
}
