package machine;

import java.io.File;
import java.io.IOException;

/**
 * Kontrola prehravani zaznamu (.iqr). Stroj A zaznamena cinnost (klavesy, BR, zasah v debuggeru,
 * Reset), stroje B pak zaznam prehraji bez klavesnice, a to s jinou rychlosti emulace a s jinou
 * volbou "INT zrychlovat s emulaci". Stav na konci prehravani se musi shodovat se stavem na konci
 * zaznamu. Pak se v zaznamu zamerne porusi hodnota nebo port instrukce IN a prehravani musi
 * rozjezd ohlasit, ne tise pokracovat.
 *
 * Spusteni (headless):
 *   java -Djava.awt.headless=true -cp &lt;tridy&gt; machine.PlaybackCheck
 */
public class PlaybackCheck {

    private static int fail = 0;

    private static void check(boolean ok, String text) {
        System.out.println((ok ? "OK   " : "FAIL ") + text);
        if (!ok) {
            fail++;
        }
    }

    public static void main(String[] args) throws Exception {
        File file = File.createTempFile("play", ".iqr");
        file.deleteOnExit();

        // ---- zaznam (stroj A)
        Iq a = DeterminismCheck.newMachine(false);
        for (int t = 0; t < 40; t++) {
            DeterminismCheck.inject(a, t);
            a.ms20();
        }
        check(a.startRecording(file.getPath()), "zahajeni zaznamu");
        for (int t = 40; t < 400; t++) {
            if (t == 200) {
                a.stopEmulation();
                a.mem.writeByte(0x4000, (byte) 0x55);
                a.startEmulation();
            }
            if (t == 300) {
                a.Reset(false);
            }
            DeterminismCheck.inject(a, t);
            a.ms20();
        }
        check(a.stopRecording(), "ukonceni zaznamu");
        long endCrc = a.stateChecksum();
        long endInstr = a.cpu.instrCount;
        Recording.Data d = Recording.read(file.getPath());

        // ---- prehrani s ruznou rychlosti a volbou INT
        replay("stejne nastaveni", file, false, 2, d, endCrc);
        replay("nSpeed 4", file, false, 4, d, endCrc);
        replay("nSpeed 1", file, false, 1, d, endCrc);
        replay("INT zrychlovany s emulaci, nSpeed 4", file, true, 4, d, endCrc);

        // ---- zvuk a smart klavesnice se do porovnani konfigurace nezahrnuji
        Iq e = DeterminismCheck.newMachine(false);
        e.getConfig().audio = true;
        e.getConfig().smartkeyboard = true;
        e.getConfig().V64ena32 = !a.getConfig().V64ena32;     // stav Video64 se nacte ze snapshotu
        check(e.startPlayback(file.getPath()), "jiny zvuk a smart klavesnice nebrani prehrani: " + e.getLastPlaybackError());
        check(e.getConfig().V64ena32 == a.getConfig().V64ena32, "zdvojovani Video64 se nastavilo podle snapshotu");
        e.stopPlayback();

        // ---- sabotaz
        File bad1 = File.createTempFile("bad1", ".iqr");
        bad1.deleteOnExit();
        rewrite(d, bad1, 1, 150);
        sabotaged("zmenena hodnota IN (frame 150+)", bad1);

        File bad2 = File.createTempFile("bad2", ".iqr");
        bad2.deleteOnExit();
        rewrite(d, bad2, 2, 100);
        sabotaged("zmeneny port IN (frame 100+)", bad2);

        File ok = File.createTempFile("okcopy", ".iqr");
        ok.deleteOnExit();
        rewrite(d, ok, 0, 0);
        replay("prepsany bez zmeny", ok, false, 2, d, endCrc);

        // ---- chybejici soubor, zaznam s jinym ROM
        Iq c = DeterminismCheck.newMachine(false);
        check(!c.startPlayback("neexistuje.iqr") && c.getLastPlaybackError().length() > 0,
                "neexistujici soubor se odmitne: " + c.getLastPlaybackError());

        System.out.println(fail == 0 ? "VSE V PORADKU" : "SELHANI: " + fail);
        System.exit(fail == 0 ? 0 : 1);
    }

    private static void replay(String name, File file, boolean intScaled, int speed,
                               Recording.Data d, long endCrc) throws Exception {
        Iq b = DeterminismCheck.newMachine(intScaled);
        b.nSpeed = speed;
        boolean started = b.startPlayback(file.getPath());
        check(started, name + ": start prehravani " + b.getLastPlaybackError());
        if (!started) {
            return;
        }
        int ticks = 0;
        while (b.isPlaying() && ticks < 6000) {
            b.ms20();
            ticks++;
        }
        check(!b.isPlaying(), name + ": prehravani skoncilo po " + ticks + " ticcich");
        check(b.getLastPlaybackError().isEmpty(), name + ": bez chyby " + b.getLastPlaybackError());
        check(b.getLastPlaybackResult().startsWith("Přehrávání dokončeno (" + d.totalFrames + " framů"),
                name + ": " + b.getLastPlaybackResult());
        check(b.stateChecksum() == endCrc, name + ": stav na konci shodny se zaznamem");
    }

    private static void sabotaged(String name, File file) throws Exception {
        Iq b = DeterminismCheck.newMachine(false);
        check(b.startPlayback(file.getPath()), name + ": start prehravani");
        int ticks = 0;
        while (b.isPlaying() && ticks < 6000) {
            b.ms20();
            ticks++;
        }
        check(!b.isPlaying(), name + ": prehravani zastaveno");
        check(b.getLastPlaybackError().contains("Rozjezd"),
                name + ": ohlaseno '" + b.getLastPlaybackError() + "'");
    }

    /** Prepise zaznam; mode 1 invertuje hodnoty IN portu 84/85/86 a mode 2 meni port prvniho IN
     *  ve framech od zadaneho cisla (mode 0 nic nemeni). */
    private static void rewrite(Recording.Data d, File out, int mode, int fromFrame) throws IOException {
        Recording.Writer w = new Recording.Writer(out.getPath(), "PlaybackCheck", d.env);
        long frameNo = 0;
        long instr = 0;
        boolean changed = false;
        for (Recording.Item it : d.items) {
            if (it.snapshot != null) {
                w.writeSnapshot(it.snapshot);
                w.begin(instr);
                continue;
            }
            for (Recording.Frame f : it.frames) {
                for (int i = 0; i < f.ports.length; i++) {
                    int port = f.ports[i];
                    int val = f.values[i];
                    if (frameNo >= fromFrame) {
                        if (mode == 1 && port >= 0x84 && port <= 0x86) {
                            val ^= 0xFF;
                            changed = true;
                        } else if (mode == 2 && i == 0 && !changed) {
                            port ^= 0x01;
                            changed = true;
                        }
                    }
                    w.logIn(port, val);
                }
                instr += f.instr;
                w.endFrame(instr, f.term);
                frameNo++;
            }
            w.flushBlock(it.checkpoint);
        }
        w.finish();
        if (mode != 0 && !changed) {
            throw new IOException("sabotaz nema co menit");
        }
    }
}
