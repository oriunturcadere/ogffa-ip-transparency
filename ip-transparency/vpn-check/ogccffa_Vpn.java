package ogccffa.sentinel;

import ac.boar.anticheat.BoarLogger;
import com.google.gson.*;

import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/**
 * Refuses VPN, hosting and Tor addresses, using public lists that are kept on disk.
 * The server lists of single VPN companies are kept in the companies folder and checked as one list.
 * Player addresses are only compared here and never sent to another service.
 * Settings are in ogccffa_vpn.json and apply within seconds, without a restart.
 */
final class ogccffa_Vpn implements AutoCloseable {
    enum Kind{VPN("vpn","https://raw.githubusercontent.com/X4BNet/lists_vpn/main/output/vpn/ipv4.txt",1000),
        HOSTING("hosting","https://raw.githubusercontent.com/X4BNet/lists_vpn/main/output/datacenter/ipv4.txt",1000),
        TOR("tor","https://check.torproject.org/torbulkexitlist",100),
        COMPANY("company",null,0); // see Source
        final String label,url;final int minimum;
        Kind(String label,String url,int minimum){this.label=label;this.url=url;this.minimum=minimum;}
    }
    /**
     * A list of VPN servers. "homes" are volunteers on normal connections: only their exact address
     * is blocked, and it stays blocked for HOME_DAYS because each download shows only some of them.
     */
    record Source(String label,String url,int hours,int minimum,boolean homes){}
    static final int HOME_DAYS=7;
    static final List<Source> SOURCES;
    static{
        var all=new ArrayList<Source>();
        // [LEFT OUT: the names and download addresses of the public VPN server lists,
        //  so that nobody can look up which VPN is missing. Nothing here touches a player.]
        SOURCES=List.copyOf(all);
    }
    record Settings(boolean enabled,boolean hosting,long hours,Set<String> players){}
    /** Sorted, merged IPv4 ranges: from[i]..to[i]. */
    record Ranges(long[] from,long[] to){
        static final Ranges EMPTY=new Ranges(new long[0],new long[0]);
        boolean contains(long ip){
            int i=Arrays.binarySearch(from,ip);if(i>=0)return true;
            i=-i-2;return i>=0&&ip<=to[i];
        }
    }
    static final String REFUSED="VPNs and proxies are not allowed on this server.\nTurn yours off and join again. If you do not use one, please contact the staff.";
    private static final long LIMIT=32L<<20;
    final Path config,folder;
    final BoarLogger log;
    private final ScheduledThreadPoolExecutor worker=new ScheduledThreadPoolExecutor(2,r->{Thread t=new Thread(r,"ogccffa-vpn-lists");t.setDaemon(true);return t;});
    private volatile Settings settings;
    private volatile Map<Kind,Ranges> lists=Map.of();
    private final Map<Object,Long> retry=new HashMap<>();
    private long read=-1;
    ogccffa_Vpn(Path config,Path folder,BoarLogger log)throws IOException{
        this.config=config;this.folder=folder;this.log=log;
        Files.createDirectories(folder);
        if(!Files.isRegularFile(config))Files.writeString(config,"{\n  \"enabled\": true,\n  \"block_hosting_companies\": true,\n  \"update_hours\": 24,\n  \"allowed_players\": []\n}\n");
        settings=parse(Files.readString(config));
        for(Kind kind:Kind.values())if(kind.url!=null&&Files.isRegularFile(file(kind)))store(kind,Files.readString(file(kind)));
        Files.createDirectories(folder.resolve("companies"));storeCompanies();
    }
    void start(){
        worker.scheduleWithFixedDelay(()->{try{reload();}catch(Exception e){log.error("ogccffa_vpn.json was not reloaded: "+e.getMessage());}},2,2,TimeUnit.SECONDS);
        // Two threads, so slow downloads never delay a changed setting.
        worker.scheduleWithFixedDelay(()->{update();updateCompanies(SOURCES);},0,5,TimeUnit.MINUTES);
    }
    Path file(Kind kind){return folder.resolve(kind.label+".txt");}
    Path file(Source source){return folder.resolve("companies").resolve(source.label+".txt");}
    static Settings parse(String text){
        JsonObject o=JsonParser.parseString(text).getAsJsonObject();
        return new Settings(!o.has("enabled")||o.get("enabled").getAsBoolean(),!o.has("block_hosting_companies")||o.get("block_hosting_companies").getAsBoolean(),
            o.has("update_hours")?Math.max(1,o.get("update_hours").getAsLong()):24,names(o,"allowed_players"));
    }
    private static Set<String> names(JsonObject o,String key){
        Set<String> result=new HashSet<>();
        if(o.has(key)&&o.get(key).isJsonArray())for(var e:o.getAsJsonArray(key))result.add(e.getAsString().trim().toLowerCase(Locale.ROOT));
        return Set.copyOf(result);
    }
    private void reload()throws IOException{
        long modified=Files.getLastModifiedTime(config).toMillis();
        if(modified==read)return;
        read=modified; // A broken file is reported once and the previous settings stay.
        settings=parse(Files.readString(config));
    }
    private void update(){
        for(Kind kind:Kind.values()){
            try{
                Settings s=settings;
                if(!s.enabled||kind.url==null||kind==Kind.HOSTING&&!s.hosting)continue;
                Path file=file(kind);long now=System.currentTimeMillis();
                if(Files.isRegularFile(file)&&now-Files.getLastModifiedTime(file).toMillis()<s.hours*3_600_000L||retry.getOrDefault(kind,0L)>now)continue;
                retry.put(kind,now+3_600_000L);
                String text=download(kind.url);
                Ranges ranges=ranges(text);
                // Never replace a good list with an error page or a cut-off download.
                if(ranges.from.length<kind.minimum)throw new IOException("only "+ranges.from.length+" entries");
                Path next=folder.resolve(kind.label+".next");
                Files.writeString(next,text);Files.move(next,file,StandardCopyOption.REPLACE_EXISTING);
                store(kind,text);
                log.info("VPN list updated: "+kind.label+", "+ranges.from.length+" ranges");
            }catch(Exception e){log.error("Could not update the "+kind.label+" list, "+(lists.containsKey(kind)?"keeping the previous one":"so it blocks nobody yet")+": "+e);}
        }
    }
    void updateCompanies(List<Source> sources){
        int changed=0;
        for(Source source:sources){
            try{
                if(!settings.enabled)return;
                Path file=file(source);long now=System.currentTimeMillis();
                if(Files.isRegularFile(file)&&now-Files.getLastModifiedTime(file).toMillis()<source.hours*3_600_000L||retry.getOrDefault(source,0L)>now)continue;
                retry.put(source,now+3_600_000L);
                String text=servers(download(source.url),source,Files.isRegularFile(file)?Files.readString(file):"",now/1000);
                Path next=file.resolveSibling(source.label+".next");
                Files.writeString(next,text);Files.move(next,file,StandardCopyOption.REPLACE_EXISTING);changed++;
            }catch(Exception e){log.warn("Could not update the VPN server list "+source.label+(Files.isRegularFile(file(source))?", keeping the previous one":"")+": "+e);}
        }
        if(changed>0)try{storeCompanies();log.info("VPN server lists updated: "+changed+" of "+sources.size()+", "+lists.get(Kind.COMPANY).from.length+" ranges");}
            catch(IOException e){log.error("Could not read the VPN server lists: "+e);}
    }
    private void storeCompanies()throws IOException{
        var all=new StringBuilder();
        try(var files=Files.newDirectoryStream(folder.resolve("companies"),"*.txt")){for(Path file:files)all.append(Files.readString(file)).append('\n');}
        if(!all.isEmpty())store(Kind.COMPANY,all.toString());
    }
    private static final Pattern ADDRESS=Pattern.compile("(?<![\\d.])(\\d{1,3}(?:\\.\\d{1,3}){3})(?:/(\\d{1,2}))?(?![\\d./])");
    /**
     * The public addresses in a downloaded list of any format, one per line. Players come out of an address
     * near the one they connect to, so two servers in the same block of 256 addresses block all of it.
     */
    static String servers(String text,Source source,String previous,long now)throws IOException{
        var ranges=new TreeSet<String>();var blocks=new TreeMap<Long,Set<Long>>();
        for(var m=ADDRESS.matcher(text);m.find();){
            long ip=address(m.group(1));if(!isPublic(ip))continue;
            if(m.group(2)==null||m.group(2).equals("32"))blocks.computeIfAbsent(ip>>8,k->new TreeSet<>()).add(ip);
            else if(Integer.parseInt(m.group(2))>=12)ranges.add(m.group());
        }
        int found=ranges.size();for(var block:blocks.values())found+=block.size();
        if(found<source.minimum)throw new IOException("only "+found+" servers");
        var result=new StringBuilder();
        if(source.homes){
            var seen=new TreeMap<String,Long>();
            for(String line:previous.split("\\R")){
                String[] parts=line.split(",");
                if(parts.length==2)try{long at=Long.parseLong(parts[1]);if(now-at<HOME_DAYS*86_400L)seen.put(parts[0],at);}catch(NumberFormatException ignored){}
            }
            for(var block:blocks.values())for(long ip:block)seen.put(text(ip),now);
            seen.forEach((ip,at)->result.append(ip).append(',').append(at).append('\n'));
            return result.toString();
        }
        for(String range:ranges)result.append(range).append('\n');
        blocks.forEach((block,ips)->{
            if(ips.size()>1)result.append(text(block<<8)).append("/24\n");
            else for(long ip:ips)result.append(text(ip)).append('\n');
        });
        return result.toString();
    }
    private static String text(long ip){return (ip>>24)+"."+(ip>>16&255)+"."+(ip>>8&255)+"."+(ip&255);}
    /** False for private, shared, loopback, link-local, multicast and reserved addresses. */
    static boolean isPublic(long ip){
        long a=ip>>24,b=ip>>16&255;
        return ip>=0&&a!=0&&a!=10&&a!=127&&a<224&&!(a==100&&b>=64&&b<128)&&!(a==169&&b==254)&&!(a==172&&b>=16&&b<32)&&!(a==192&&b==168);
    }
    private static String download(String url)throws IOException{
        var connection=(HttpURLConnection)URI.create(url).toURL().openConnection();
        connection.setRequestProperty("User-Agent","vpn-list-updater");
        connection.setConnectTimeout(10_000);connection.setReadTimeout(20_000);
        try{
            if(connection.getResponseCode()!=200)throw new IOException("HTTP "+connection.getResponseCode());
            try(var in=connection.getInputStream()){
                byte[] data=in.readNBytes((int)LIMIT+1);if(data.length>LIMIT)throw new IOException("list is too large");
                return new String(data,StandardCharsets.US_ASCII);
            }
        }finally{connection.disconnect();}
    }
    private synchronized void store(Kind kind,String text){var next=new EnumMap<Kind,Ranges>(Kind.class);next.putAll(lists);next.put(kind,ranges(text));lists=next;}
    void set(Kind kind,String text){store(kind,text);}
    static Ranges ranges(String text){
        var found=new ArrayList<long[]>();
        for(String line:text.split("\\R")){
            int comma=line.indexOf(',');if(comma>=0)line=line.substring(0,comma); // the time a home address was last seen
            line=line.trim();if(line.isEmpty()||line.startsWith("#"))continue;
            int slash=line.indexOf('/');long ip=address(slash<0?line:line.substring(0,slash));int bits=32;
            try{if(slash>=0)bits=Integer.parseInt(line.substring(slash+1));}catch(NumberFormatException e){continue;}
            if(ip<0||bits<8||bits>32)continue;
            long size=1L<<(32-bits),start=ip/size*size;found.add(new long[]{start,start+size-1});
        }
        found.sort(Comparator.comparingLong(r->r[0]));
        var merged=new ArrayList<long[]>();
        for(long[] r:found){
            long[] last=merged.isEmpty()?null:merged.getLast();
            if(last!=null&&r[0]<=last[1]+1)last[1]=Math.max(last[1],r[1]);else merged.add(r);
        }
        return new Ranges(merged.stream().mapToLong(r->r[0]).toArray(),merged.stream().mapToLong(r->r[1]).toArray());
    }
    /** An IPv4 address as a number, or -1. */
    static long address(String text){
        String[] parts=text.split("\\.",-1);if(parts.length!=4)return -1;
        long value=0;
        for(String part:parts){
            if(part.isEmpty()||part.length()>3||!part.chars().allMatch(c->c>='0'&&c<='9'))return -1;
            int n=Integer.parseInt(part);if(n>255)return -1;value=value<<8|n;
        }
        return value;
    }
    /** The matching list, or null when the player may join. */
    Kind check(String name,InetAddress from){return settings.players.contains(name.toLowerCase(Locale.ROOT))?null:listed(from);}
    /** The list that contains an address, whoever uses it. */
    Kind listed(InetAddress from){
        Settings s=settings;
        if(!s.enabled||from==null||from.isLoopbackAddress()||from.isSiteLocalAddress()||from.isLinkLocalAddress())return null;
        String text=from.getHostAddress();
        long ip=address(text);if(ip<0)return null; // The public port is IPv4 only.
        for(Kind kind:Kind.values()){
            if(kind==Kind.HOSTING&&!s.hosting)continue;
            Ranges r=lists.get(kind);if(r!=null&&r.contains(ip))return kind;
        }
        return null;
    }
    @Override public void close(){worker.shutdownNow();}
}