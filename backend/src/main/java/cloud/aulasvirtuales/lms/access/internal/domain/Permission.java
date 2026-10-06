package cloud.aulasvirtuales.lms.access.internal.domain;

public enum Permission {
    ALLOW((short) 1), PREVENT((short) -1), PROHIBIT((short) -1000);
    public final short value;
    Permission(short value) { this.value = value; }
    public static Permission of(short v) {
        for (Permission p : values()) if (p.value == v) return p;
        throw new IllegalArgumentException("permission " + v);
    }
}
