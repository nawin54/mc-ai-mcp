package mcai.core;

/** Session rotation in degrees (multiples of 90). */
public enum Rotation {
    ZERO(0), NINETY(90), ONE_EIGHTY(180), TWO_SEVENTY(270);

    public final int degrees;

    Rotation(int degrees) {
        this.degrees = degrees;
    }

    public static Rotation of(int degrees) {
        for (Rotation r : values()) {
            if (r.degrees == degrees) return r;
        }
        throw new IllegalArgumentException("rotation must be 0/90/180/270, got " + degrees);
    }
}
