package machine;

import java.io.File;

/**
 * Kontrola rewindu behem zaznamu: stroj A zaznamenava, v tiku 250 se vrati o 2 s a pokracuje jinak
 * (jiny skript vstupu); pak se zaznam ukonci a prehraje na stroji B, ktery musi skoncit bez rozjezdu
 * ve stejnem stavu. Totez s navratem o vic, nez je historie (na zacatek zaznamu).
 *
 * Spusteni (headless):
 *   java -Djava.awt.headless=true -cp &lt;tridy&gt; machine.RewindCheck
 */
public class RewindCheck {

    private static int fail = 0;

    private static void check(boolean ok, String text) {
        System.out.println((ok ? "OK   " : "FAIL ") + text);
        if (!ok) {
            fail++;
        }
    }

    public static void main(String[] args) throws Exception {
        run("o 2 s", 2, 150);
        run("o vic nez je historie (na zacatek)", 100000, 120);
        System.out.println(fail == 0 ? "VSE V PORADKU" : "SELHANI: " + fail);
        System.exit(fail == 0 ? 0 : 1);
    }

    private static void run(String name, int seconds, int ticksAfter) throws Exception {
        File file = File.createTempFile("rewind", ".iqr");
        file.deleteOnExit();
        Iq a = DeterminismCheck.newMachine(false);
        for (int t = 0; t < 40; t++) {
            DeterminismCheck.inject(a, t);
            a.ms20();
        }
        check(a.startRecording(file.getPath()), name + ": zahajeni zaznamu");
        for (int t = 40; t < 250; t++) {
            DeterminismCheck.inject(a, t);
            a.ms20();
        }
        long sizeBefore = file.length();
        int available = a.getRewindAvailableSeconds();
        check(available >= 3, name + ": historie " + available + " s");

        check(a.rewindRecording(seconds), name + ": rewind " + a.getLastRecordingError());
        check(a.isRecording(), name + ": zaznam bezi dal");
        check(file.length() < sizeBefore, name + ": soubor se zkratil z " + sizeBefore + " na " + file.length() + " B");
        a.startEmulation();
        for (int t = 0; t < ticksAfter; t++) {
            DeterminismCheck.inject(a, 400 + t);     // jiny skript vstupu nez pred rewindem
            a.ms20();
        }
        check(a.stopRecording(), name + ": ukonceni zaznamu " + a.getLastRecordingError());
        long endCrc = a.stateChecksum();

        Recording.Data d = Recording.read(file.getPath());
        check(d.complete, name + ": zaznam je kompletni");
        long int6 = 0;
        for (Recording.Item it : d.items) {
            if (it.frames != null) {
                for (Recording.Frame f : it.frames) {
                    if (f.term == Recording.TERM_INT6) {
                        int6++;
                    }
                }
            }
        }
        System.out.println("INFO " + name + ": INT 6 v zaznamu " + int6 + ", framu " + d.totalFrames);
        check(int6 < 210 + ticksAfter, name + ": odbocka je zahozena (INT 6 " + int6 + " < " + (210 + ticksAfter) + ")");

        Iq b = DeterminismCheck.newMachine(true);
        b.nSpeed = 4;
        check(b.startPlayback(file.getPath()), name + ": start prehravani " + b.getLastPlaybackError());
        int ticks = 0;
        while (b.isPlaying() && ticks < 6000) {
            b.ms20();
            ticks++;
        }
        check(b.getLastPlaybackError().isEmpty(), name + ": prehravani bez chyby " + b.getLastPlaybackError());
        check(b.getLastPlaybackResult().startsWith("Přehrávání dokončeno (" + d.totalFrames + " framů"),
                name + ": " + b.getLastPlaybackResult());
        check(b.stateChecksum() == endCrc, name + ": stav na konci shodny se zaznamem");
    }
}
