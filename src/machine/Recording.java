package machine;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * Formát záznamu činnosti .iqr (signatura "IQR!"), obdoba RZX ze ZX Spectra.
 *
 * Záznam obsahuje počáteční snapshot (.isn) a posloupnost framů. Frame je úsek
 * činnosti CPU mezi dvěma událostmi (přerušení INT 6 / INT 5, rozdělení nebo konec):
 * počet provedených instrukcí, druh události, která frame ukončila, a hodnoty
 * vrácené instrukcemi IN (port a hodnota). Při přehrávání se hodnoty IN vrací
 * zpět a periferie se nevolají, takže přehrání nezávisí na klávesnici, pásce ani
 * na časování. Zdržení periferií (wait states) emulátor nemodeluje, záznam tedy
 * reprodukuje chování emulátoru, ne reálného stroje.
 *
 * Soubor (vše little-endian):
 *   "IQR!", verze (1 B), příznaky (1 B, zatím 0), pak bloky:
 *     id (1 B), délka (4 B), data
 *   0x10 tvůrce        – řetězec UTF-8
 *   0x20 prostředí     – konfigurace modulů (10 B), autostart příznaky (3 B), CRC32 sady ROM (4 B)
 *   0x30 snapshot      – obraz .isn
 *   0x80 framy         – počet framů (4 B), délka po dekompresi (4 B), kontrolní součet (4 B),
 *                        pak deflate: pro každý frame varint počet instrukcí, druh události (1 B),
 *                        varint počet IN, dvojice (port, hodnota)
 *   0xFF konec         – celkový počet framů (4 B)
 * Kontrolní součet bloku framů je CRC32 stavu stroje (registry, RAM, VRAM) v okamžiku
 * těsně před událostí, která ukončila poslední frame bloku.
 * Za blokem, jehož poslední frame končí událostí SPLIT, následuje blok snapshot
 * s novým výchozím stavem (zásah mimo CPU: načtení snapshotu, úpravy v debuggeru, Reset...).
 */
public final class Recording {

    public static final byte[] MAGIC = {'I', 'Q', 'R', '!'};
    public static final int VERSION = 1;

    public static final int BLOCK_CREATOR = 0x10;
    public static final int BLOCK_ENV = 0x20;
    public static final int BLOCK_SNAPSHOT = 0x30;
    public static final int BLOCK_FRAMES = 0x80;
    public static final int BLOCK_END = 0xFF;

    /** Co frame ukončilo. */
    public static final int TERM_INT6 = 0;
    public static final int TERM_INT5 = 1;
    public static final int TERM_SPLIT = 2;
    public static final int TERM_END = 3;

    /** Po tolika framech se zapíše další blok (a kontrolní součet). Frame trvá přibližně 20 ms. */
    public static final int FRAMES_PER_BLOCK = 50;

    private Recording() {
    }

    // ------------------------------------------------------------------ model

    public static final class Frame {
        public long instr;
        public int term;
        public int[] ports = new int[0];
        public int[] values = new int[0];
    }

    /** Prostředí, ve kterém byl záznam pořízen. */
    public static final class Environment {
        public byte[] config = new byte[10];
        public boolean amosAutorun;
        public boolean felAutorun;
        public boolean sdromAutorun;
        public long romCrc;
    }

    /** Jedna položka záznamu: snapshot, nebo blok framů s kontrolním součtem. */
    public static final class Item {
        public byte[] snapshot;                 // != null: snapshot
        public List<Frame> frames;              // != null: framy
        public long checkpoint;                 // CRC32 stavu před událostí posledního framu
    }

    public static final class Data {
        public String creator = "";
        public Environment env = new Environment();
        public List<Item> items = new ArrayList<Item>();
        public long totalFrames;
        public boolean complete;                // false: soubor je useknutý (chybí blok konce)
    }

    // ------------------------------------------------------------ pomocne cteni

    static void writeVarint(OutputStream out, long v) throws IOException {
        while (v >= 0x80) {
            out.write((int) ((v & 0x7f) | 0x80));
            v >>>= 7;
        }
        out.write((int) v);
    }

    static long readVarint(InputStream in) throws IOException {
        long v = 0;
        int shift = 0;
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("Neocekavany konec zaznamu");
            }
            v |= (long) (b & 0x7f) << shift;
            if ((b & 0x80) == 0) {
                return v;
            }
            shift += 7;
            if (shift > 63) {
                throw new IOException("Poskozeny zaznam (varint)");
            }
        }
    }

    static void write32(OutputStream out, long v) throws IOException {
        out.write((int) (v & 0xff));
        out.write((int) ((v >>> 8) & 0xff));
        out.write((int) ((v >>> 16) & 0xff));
        out.write((int) ((v >>> 24) & 0xff));
    }

    static long read32(InputStream in) throws IOException {
        long v = 0;
        for (int i = 0; i < 4; i++) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("Neocekavany konec zaznamu");
            }
            v |= (long) b << (8 * i);
        }
        return v;
    }

    static void readFully(InputStream in, byte[] buf) throws IOException {
        int done = 0;
        while (done < buf.length) {
            int n = in.read(buf, done, buf.length - done);
            if (n < 0) {
                throw new EOFException("Neocekavany konec zaznamu");
            }
            done += n;
        }
    }

    // ----------------------------------------------------------------- zapis

    public static final class Writer {

        private final FileOutputStream fos;
        private final BufferedOutputStream out;
        private final ByteArrayOutputStream raw = new ByteArrayOutputStream(16384);
        private final ByteArrayOutputStream curIn = new ByteArrayOutputStream(256);
        private int curInCount;
        private int framesInBlock;
        private long totalFrames;
        private long lastBoundary;

        /** CRC32 stavu stroje v okamžiku posledního zastavení emulace (pro blok před rozdělením). */
        public long pauseChecksum;

        public Writer(String filename, String creator, Environment env) throws IOException {
            fos = new FileOutputStream(filename);
            out = new BufferedOutputStream(fos);
            out.write(MAGIC);
            out.write(VERSION);
            out.write(0);

            byte[] c = creator.getBytes("UTF-8");
            writeBlockHeader(BLOCK_CREATOR, c.length);
            out.write(c);

            writeBlockHeader(BLOCK_ENV, env.config.length + 3 + 4);
            out.write(env.config);
            out.write(env.amosAutorun ? 1 : 0);
            out.write(env.felAutorun ? 1 : 0);
            out.write(env.sdromAutorun ? 1 : 0);
            write32(out, env.romCrc);
        }

        private void writeBlockHeader(int id, long length) throws IOException {
            out.write(id);
            write32(out, length);
        }

        public void writeSnapshot(byte[] snapshot) throws IOException {
            writeBlockHeader(BLOCK_SNAPSHOT, snapshot.length);
            out.write(snapshot);
        }

        /** Od tohoto okamžiku se instrukce počítají do prvního framu. */
        public void begin(long instrNow) {
            lastBoundary = instrNow;
            curIn.reset();
            curInCount = 0;
        }

        /** Pocet bajtu zapsanych do souboru (po vyprazdneni bufferu). */
        public long position() throws IOException {
            out.flush();
            return fos.getChannel().position();
        }

        /** Orizne soubor na zadanou delku (konec posledniho kompletniho bloku) a zahodi rozpracovane framy.
         *  Pokracuje se zapisem od tohoto mista; dalsi frame zacina volanim begin(). */
        public void rewindTo(long offset, long frames) throws IOException {
            out.flush();
            java.nio.channels.FileChannel ch = fos.getChannel();
            ch.truncate(offset);
            ch.position(offset);
            raw.reset();
            curIn.reset();
            curInCount = 0;
            framesInBlock = 0;
            totalFrames = frames;
        }

        public void logIn(int port, int value) {
            curIn.write(port & 0xff);
            curIn.write(value & 0xff);
            curInCount++;
        }

        /** Ukončí frame událostí a vrátí true, pokud je čas zapsat blok framů. */
        public boolean endFrame(long instrNow, int term) {
            try {
                writeVarint(raw, instrNow - lastBoundary);
                raw.write(term);
                writeVarint(raw, curInCount);
                curIn.writeTo(raw);
            } catch (IOException ex) {
                throw new IllegalStateException(ex);        // zapis do pameti nemuze selhat
            }
            curIn.reset();
            curInCount = 0;
            lastBoundary = instrNow;
            framesInBlock++;
            totalFrames++;
            return framesInBlock >= FRAMES_PER_BLOCK;
        }

        /** Zapíše nahromaděné framy jako blok s kontrolním součtem. */
        public void flushBlock(long checkpoint) throws IOException {
            if (framesInBlock == 0) {
                return;
            }
            byte[] rawBytes = raw.toByteArray();
            ByteArrayOutputStream packed = new ByteArrayOutputStream(rawBytes.length / 2 + 16);
            DeflaterOutputStream dos = new DeflaterOutputStream(packed, new Deflater(Deflater.BEST_SPEED));
            dos.write(rawBytes);
            dos.finish();
            dos.close();

            writeBlockHeader(BLOCK_FRAMES, 12 + packed.size());
            write32(out, framesInBlock);
            write32(out, rawBytes.length);
            write32(out, checkpoint);
            packed.writeTo(out);

            out.flush();            // po havarii/ukonceni zustanou hotove bloky v souboru
            raw.reset();
            framesInBlock = 0;
        }

        public long getTotalFrames() {
            return totalFrames;
        }

        public void finish() throws IOException {
            writeBlockHeader(BLOCK_END, 4);
            write32(out, totalFrames);
            out.flush();
            out.close();
        }

        public void abort() {
            try {
                out.close();
            } catch (IOException ex) {
                // zaznam je uz stejne poskozeny
            }
        }
    }

    // ------------------------------------------------------------------ cteni

    public static Data read(String filename) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(filename));
        try {
            return read(in);
        } finally {
            in.close();
        }
    }

    public static Data read(InputStream in) throws IOException {
        byte[] magic = new byte[4];
        try {
            readFully(in, magic);
        } catch (EOFException ex) {
            throw new IOException("Soubor je prilis kratky, neni to zaznam IQR");
        }
        for (int i = 0; i < 4; i++) {
            if (magic[i] != MAGIC[i]) {
                throw new IOException("Toto neni zaznam IQR (chybi signatura IQR!)");
            }
        }
        int version = in.read();
        if (version != VERSION) {
            throw new IOException("Nepodporovana verze zaznamu: " + version
                    + " (tato verze emulatoru umi " + VERSION + ")");
        }
        in.read();                                  // priznaky

        Data data = new Data();
        while (true) {
            int id = in.read();
            if (id < 0) {
                return data;                        // useknuty soubor bez bloku konce
            }
            long length;
            try {
                length = read32(in);
            } catch (EOFException ex) {
                return data;
            }
            byte[] payload = new byte[(int) length];
            try {
                readFully(in, payload);
            } catch (EOFException ex) {
                return data;                        // posledni blok je useknuty
            }
            ByteArrayInputStream p = new ByteArrayInputStream(payload);
            switch (id) {
                case BLOCK_CREATOR:
                    data.creator = new String(payload, "UTF-8");
                    break;
                case BLOCK_ENV:
                    readFully(p, data.env.config);
                    data.env.amosAutorun = p.read() != 0;
                    data.env.felAutorun = p.read() != 0;
                    data.env.sdromAutorun = p.read() != 0;
                    data.env.romCrc = read32(p);
                    break;
                case BLOCK_SNAPSHOT: {
                    Item item = new Item();
                    item.snapshot = payload;
                    data.items.add(item);
                    break;
                }
                case BLOCK_FRAMES:
                    data.items.add(readFrames(p));
                    break;
                case BLOCK_END:
                    data.totalFrames = read32(p);
                    data.complete = true;
                    return data;
                default:
                    // neznamy blok se preskoci
                    break;
            }
        }
    }

    private static Item readFrames(InputStream p) throws IOException {
        int count = (int) read32(p);
        int rawLength = (int) read32(p);
        Item item = new Item();
        item.checkpoint = read32(p);
        byte[] raw = new byte[rawLength];
        InflaterInputStream iis = new InflaterInputStream(p);
        readFully(iis, raw);
        ByteArrayInputStream r = new ByteArrayInputStream(raw);
        item.frames = new ArrayList<Frame>(count);
        for (int i = 0; i < count; i++) {
            Frame f = new Frame();
            f.instr = readVarint(r);
            f.term = r.read();
            int ins = (int) readVarint(r);
            f.ports = new int[ins];
            f.values = new int[ins];
            for (int k = 0; k < ins; k++) {
                f.ports[k] = r.read();
                f.values[k] = r.read();
            }
            item.frames.add(f);
        }
        return item;
    }
}
