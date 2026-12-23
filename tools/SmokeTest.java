import com.fishbot.*;

public class SmokeTest {
    static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        System.out.println("OK " + name);
    }

    public static void main(String[] args) {
        HoldPilot h = new HoldPilot();
        check(h.decide(0, 600, 700, 850, Double.NaN) == 0, "HoldPilot: marker above zone, no press");
        h.reset();
        int d = h.decide(0, 900, 700, 850, Double.NaN);
        check(d >= h.minMs && d <= h.maxMs, "HoldPilot: marker below zone, press in limits");
        h.setLegacy(true);
        check(h.maxMs == 1500, "HoldPilot: legacy maxMs 1500");
        check(!new TapPilot().decide(0, 600, 700, 850), "TapPilot: no tap above zone");
        check(new TapPilot().decide(0, 900, 700, 850), "TapPilot: tap below zone");
        int[] black = new int[400 * 1220];
        check(Vision.findZone(black, 400, 1220, 1.0) == null, "Vision: no zone on black frame");
        check(!Vision.hasBite(black, 400, 1220, 1.0), "Vision: no bite on black frame");
    }
}
