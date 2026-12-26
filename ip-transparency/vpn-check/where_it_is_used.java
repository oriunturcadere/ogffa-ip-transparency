// Two excerpts. This is the only place that asks the VPN check about a player.

// ogccffa_BoarPlugin.java
    private boolean refusedVpn(ProxiedPlayer p,ogccffa_Enforcer enforcer){
        var kind=vpn.check(p.getName(),p.getAddress()==null?null:p.getAddress().getAddress());
        if(kind!=null)enforcer.refused(p,kind);
        return kind!=null;
    }

// ogccffa_Enforcer.java: what the staff and the log get to know about it.
    /** The address is never written anywhere. */
    void refused(ProxiedPlayer p,ogccffa_Vpn.Kind kind){
        logbook.append(p.getName(),p.getUniqueId(),"VPN | refused | list="+kind.label);
        logbook.action(p.getName()+" was refused: VPN (list="+kind.label+")");
        tellStaff(S+"9[S] "+S+"b"+p.getName()+" "+S+"7was refused: "+S+"4VPN "+S+"f(list="+kind.label+")");
    }
