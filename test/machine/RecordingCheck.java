package machine;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;

/**
 * Kontrola zaznamu cinnosti (.iqr): stroj se rizi rucne po tiscich jako v DeterminismCheck,
 * pri tiku 40 se zahaji zaznam, pri tiku 200 se simuluje zasah v debuggeru (pozastaveni,
 * uprava pameti, pokracovani), pri tiku 300 Reset (F7) a pri tiku 400 se zaznam ukonci.
 * Pak se soubor precte a porovna s tim, co se skutecne stalo.
 *
 * Spusteni (headless):
 *   java -Djava.awt.headless=true -cp &lt;tridy&gt; machine.RecordingCheck [intScaled]
 */
public class RecordingCheck {

    private static int fail = 0;

    private static void check(boolean ok, String text) {
        System.out.println((ok ? "OK   " : "FAIL ") + text);
        if (!ok) {
            fail++;
        }
    }

    public static void main(String[] args) throws Exception {
        boolean intScaled = args.length > 0 && args[0].equalsIgnoreCase("intScaled");
        File file = File.createTempFile("check", ".iqr");
        file.deleteOnExit();

        Iq iq = DeterminismCheck.newMachine(intScaled);
        int ticksBefore = 0;
        int ticksRecorded = 0;

        for (int t = 0; t < 40; t++) {
            DeterminismCheck.inject(iq, t);
            iq.ms20();
            ticksBefore++;
        }

        check(iq.startRecording(file.getPath()), "zahajeni zaznamu");
        check(iq.isRecording(), "isRecording po zahajeni");
        check(!iq.startRecording(file.getPath()), "druhy start zaznamu se odmitne");
        long instrStart = iq.cpu.instrCount;

        for (int t = 40; t < 400; t++) {
            if (t == 200) {                     // zasah v debuggeru
                iq.stopEmulation();
                iq.mem.writeByte(0x4000, (byte) 0x55);        // RAM (pri 32 KB je RAM jen 0-0x7FFF)
                iq.startEmulation();
            }
            if (t == 300) {                     // Reset (F7)
                iq.Reset(false);
            }
            DeterminismCheck.inject(iq, t);
            iq.ms20();
            ticksRecorded++;
        }
        long instrEnd = iq.cpu.instrCount;
        check(iq.stopRecording(), "ukonceni zaznamu " + iq.getLastRecordingError());
        check(!iq.isRecording(), "isRecording po ukonceni");

        Recording.Data d = Recording.read(file.getPath());
        System.out.println("INFO soubor " + file.length() + " B, tvurce '" + d.creator + "', polozek "
                + d.items.size());

        check(d.complete, "zaznam je kompletni (blok konce)");

        int snapshots = 0, int6 = 0, int5 = 0, split = 0, end = 0;
        long instrSum = 0, frames = 0, ins = 0;
        Set<Integer> ports = new TreeSet<Integer>();
        for (Recording.Item it : d.items) {
            if (it.snapshot != null) {
                snapshots++;
                continue;
            }
            for (Recording.Frame f : it.frames) {
                frames++;
                instrSum += f.instr;
                ins += f.ports.length;
                for (int p : f.ports) {
                    ports.add(p);
                }
                if (f.term == Recording.TERM_SPLIT) {
                    System.out.println("INFO rozdeleni po framu " + (frames - 1) + " (tik " + (40 + frames - 1) + ")");
                }
                switch (f.term) {
                    case Recording.TERM_INT6: int6++; break;
                    case Recording.TERM_INT5: int5++; break;
                    case Recording.TERM_SPLIT: split++; break;
                    case Recording.TERM_END: end++; break;
                    default: fail++; System.out.println("FAIL neznama udalost " + f.term);
                }
            }
        }
        check(snapshots == 3, "snapshotu: " + snapshots + " (pocatecni + zasah v debuggeru + Reset)");
        check(split == 2, "rozdeleni: " + split);
        check(int5 == 1, "INT 5 (BR): " + int5);
        check(end == 1, "udalost konce: " + end);
        check(int6 == ticksRecorded, "INT 6: " + int6 + " (tiku behem zaznamu " + ticksRecorded + ")");
        check(instrSum == instrEnd - instrStart,
                "soucet instrukci ve framech " + instrSum + " = skutecnost " + (instrEnd - instrStart));
        check(frames == d.totalFrames, "pocet framu " + frames + " = blok konce " + d.totalFrames);
        check(ins > 0, "zaznamenanych IN: " + ins + ", porty " + hex(ports));
        check(d.env.romCrc == iq.mem.romChecksum(), "CRC sady ROM v prostredi");
        byte[] snap0 = d.items.get(0).snapshot;
        check(snap0 != null && snap0.length > 60000, "pocatecni snapshot ma " + (snap0 == null ? 0 : snap0.length) + " B");
        check(snap0 != null && snap0[0] == 'I' && snap0[1] == 'S' && snap0[2] == 'N', "pocatecni snapshot ma signaturu ISN");
        check(snap0 != null && Arrays.equals(d.env.config, Arrays.copyOfRange(snap0, 4, 14)),
                "konfigurace v prostredi se shoduje s konfiguraci ve snapshotu");

        // useknuty soubor se musi precist bez vyjimky a bez bloku konce
        byte[] all = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int done = 0;
            while (done < all.length) {
                int n = in.read(all, done, all.length - done);
                if (n < 0) break;
                done += n;
            }
        }
        File cut = File.createTempFile("cut", ".iqr");
        cut.deleteOnExit();
        try (FileOutputStream out = new FileOutputStream(cut)) {
            out.write(all, 0, all.length * 2 / 3);
        }
        Recording.Data dc = Recording.read(cut.getPath());
        check(!dc.complete && !dc.items.isEmpty(), "useknuty soubor: " + dc.items.size() + " polozek, nekompletni");

        // chybny soubor
        File bad = File.createTempFile("bad", ".iqr");
        bad.deleteOnExit();
        try (FileOutputStream out = new FileOutputStream(bad)) {
            out.write(new byte[] {'N', 'E', 'S', '!', 1, 0});
        }
        boolean rejected = false;
        try {
            Recording.read(bad.getPath());
        } catch (IOException ex) {
            rejected = true;
        }
        check(rejected, "soubor bez signatury IQR! se odmitne");

        System.out.println(fail == 0 ? "VSE V PORADKU" : "CHYB: " + fail);
        System.exit(fail == 0 ? 0 : 1);
    }

    private static String hex(Set<Integer> ports) {
        StringBuilder sb = new StringBuilder();
        for (int p : ports) {
            sb.append(String.format("%02X ", p));
        }
        return sb.toString().trim();
    }
}
