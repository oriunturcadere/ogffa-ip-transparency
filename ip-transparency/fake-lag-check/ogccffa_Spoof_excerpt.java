// Everything in ogccffa_Spoof.java that sees an address, as it runs on the server.
// [LEFT OUT: the rules by which fake lag is recognised, so that nobody learns how to
//  avoid them. They get ping numbers only: line.judge(settings, expected ping,
//  is it a satellite connection, time). No address goes in.]

    private void check(ProxiedPlayer p,Line line,long now){
        long ping=p.getPing();if(ping>=0)line.network(ping);
        Settings s=settings;InetAddress address=p.getAddress()==null?null:p.getAddress().getAddress();
        double expected=Double.NaN;boolean satellite=false,isPublic=address!=null&&ogccffa_Places.isPublic(address);
        if(isPublic){
            InetAddress own=s.server==null?ogccffa_Places.own():null;
            var from=s.server!=null?s.server:own==null?null:places.find(own);var at=places.find(address);
            if(from!=null&&at!=null)expected=ogccffa_Places.expected(from.km(at));
            satellite=places.satellite(address);
        }
        if(line.measured(now)){
            double net=line.networkPing(),game=line.gamePing(now);
            if(isPublic&&/* [LEFT OUT: when it is worth asking] */&&(line.routerAsked==Long.MIN_VALUE||now-line.routerAsked>300*SECOND)){
                line.routerAsked=now;worker.execute(()->line.router=router(address));
            }
            if(line.saved==Long.MIN_VALUE||now-line.saved>300*SECOND){line.saved=now;enforcer.logbook.network(p.getUniqueId(),net,game,line.jitter(),net-expected);}
        }
        Verdict v=line.judge(s,expected,satellite,now);
        if(v==null)return;
        Long before=line.reported.get(v.rule);
        boolean kick=v.certain&&s.kick&&!s.allowed.contains(p.getName().toLowerCase(Locale.ROOT))&&!everyone(before==null,now);
        if(!kick&&before!=null&&now-before<600*SECOND)return;
        line.reported.put(v.rule,now);
        enforcer.spoof(p,v,kick);
        if(kick){kicked.put(p.getUniqueId(),System.currentTimeMillis());kicked.values().removeIf(at->System.currentTimeMillis()-at>3_600_000L);p.disconnect(KICK);}
    }

    private static final Pattern TIME=Pattern.compile("[=<]\\s*(\\d+(?:[.,]\\d+)?)\\s*ms");
    /** The lowest ping time in the output of the system's ping program, in any language; -1 without an answer. */
    static double lowest(String output){
        double best=-1;
        for(String line:output.split("\\R"))if(line.toUpperCase(Locale.ROOT).contains("TTL")){
            var m=TIME.matcher(line);if(!m.find())continue;
            double value=Math.max(.5,Double.parseDouble(m.group(1).replace(',','.')));if(best<0||value<best)best=value;
        }
        return best;
    }
    static double router(InetAddress address){
        Process process=null;
        try{
            boolean windows=System.getProperty("os.name").startsWith("Windows");
            process=new ProcessBuilder(windows?List.of("ping","-n","5","-w","1000",address.getHostAddress()):List.of("ping","-n","-c","5","-W","1",address.getHostAddress())).redirectErrorStream(true).start();
            process.getOutputStream().close();
            if(!process.waitFor(15,TimeUnit.SECONDS))return -1;
            return lowest(new String(process.getInputStream().readAllBytes(),StandardCharsets.ISO_8859_1));
        }catch(java.io.IOException e){return -1;}
        catch(InterruptedException e){Thread.currentThread().interrupt();return -1;}
        finally{if(process!=null)process.destroyForcibly();}
    }

// ogccffa_Logbook.java: the ping numbers that are saved, for 30 days. "above" is how
// much slower the connection is than its rough distance suggests.
    /** Ping numbers for the console command "spoof". */
    void network(UUID id,double network,double game,double jitter,double above){
        if(worker.isShutdown()||worker.getQueue().size()>4096)return;
        long now=System.currentTimeMillis();
        try{worker.execute(()->guard(()->{
            try(var connection=DriverManager.getConnection("jdbc:sqlite:"+database);var statement=connection.createStatement()){
                statement.execute("PRAGMA busy_timeout=2000");
                try(var insert=connection.prepareStatement("INSERT INTO network_samples(uuid,created_ms,network,game,jitter,above) VALUES(?,?,?,?,?,?)")){
                    insert.setString(1,id.toString());insert.setLong(2,now);insert.setDouble(3,network);insert.setDouble(4,game);insert.setDouble(5,jitter);
                    if(Double.isNaN(above))insert.setNull(6,java.sql.Types.REAL);else insert.setDouble(6,above);
                    insert.executeUpdate();
                }
                try(var old=connection.prepareStatement("DELETE FROM network_samples WHERE created_ms<?")){old.setLong(1,now-30L*86_400_000L);old.executeUpdate();}
            }
        }));}catch(RejectedExecutionException ignored){}
    }
