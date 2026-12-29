package com.nekoyukke.tarkovtacz.gun;

public enum AmmoType {
    FMJ("fmj"), AP("ap"), HP("hp"), TRACER("tracer"), SUBSONIC("subsonic");
    public final String id;
    AmmoType(String id) { this.id = id; }
    public static AmmoType byId(String s) {
        if (s != null) for (AmmoType t : values()) if (t.id.equalsIgnoreCase(s)) return t;
        return FMJ;
    }
}
