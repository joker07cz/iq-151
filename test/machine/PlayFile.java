package machine;

import java.lang.reflect.Field;
import java.util.Timer;
import java.util.TimerTask;

/**
 * Bezhlave prehraje zaznam .iqr s konfiguraci z JIQ151.config v aktualnim adresari
 * (tedy s konfiguraci emulatoru, ve kterem zaznam vznikl) a vypise vysledek.
 *
 * Spusteni:
 *   java -Djava.awt.headless=true -cp &lt;tridy&gt; machine.PlayFile zaznam.iqr [rychlost] [intScaled|-] [obrazovka.png]
 */
public class PlayFile {

    public static void main(String[] args) throws Exception {
        Iq iq = new Iq();
        // konfigurace modulu se vezme ze zaznamu (jako by ji uzivatel nastavil v Settings)
        byte[] c = Recording.read(args[0]).env.config;
        utils.Config.mainmodule = c[0];
        utils.Config.monitor = c[1];
        utils.Config.video64 = c[2];
        utils.Config.mem64 = c[3] != 0;
        utils.Config.grafik = c[4] != 0;
        utils.Config.sdrom = c[5] != 0;
        utils.Config.bDisc2 = c[6] != 0;
        utils.Config.audio = false;
        utils.Config.smartkeyboard = c[8] != 0;
        Config cf = iq.getConfig();
        cf.setMain(c[0]);
        cf.setMonitor(c[1]);
        cf.setVideo(c[2]);
        cf.setMem64(c[3] != 0);
        cf.setGrafik(c[4] != 0);
        cf.setSDRom(c[5] != 0);
        cf.setDisc2(c[6] != 0);
        cf.setAudio(c[7] != 0);       // jen v konfiguraci; zvuk se v testu neinicializuje
        cf.setSmartKbd(c[8] != 0);
        cf.V64ena32 = c[9] != 0;
        Field tim = Iq.class.getDeclaredField("tim");
        tim.setAccessible(true);
        ((Timer) tim.get(iq)).cancel();
        tim.set(iq, new Timer("noop", true) {
            @Override
            public void scheduleAtFixedRate(TimerTask task, long delay, long period) {
            }
        });
        if (args.length > 1) {
            iq.nSpeed = Integer.parseInt(args[1]);
        }
        iq.setIntScaled(args.length > 2 && args[2].equalsIgnoreCase("intScaled"));
        iq.Reset(true);

        if (!iq.startPlayback(args[0])) {
            System.out.println("CHYBA: " + iq.getLastPlaybackError());
            System.exit(1);
        }
        int ticks = 0;
        while (iq.isPlaying() && ticks < 100000) {
            iq.ms20();
            ticks++;
        }
        if (args.length > 3) {
            iq.redrawScreen();
            javax.imageio.ImageIO.write(iq.getImage(), "png", new java.io.File(args[3]));
        }
        if (args.length > 4) {
            iq.startEmulation();
            long c0 = iq.cpu.instrCount;
            for (int i = 0; i < 20; i++) {
                iq.ms20();
            }
            System.out.println("po prehrani: nSpeed " + iq.getSpeed() + ", instrukci na tik " + (iq.cpu.instrCount - c0) / 20);
        }
        System.out.println(iq.getLastPlaybackResult() + " (" + ticks + " tiku)");
        System.exit(iq.getLastPlaybackError().isEmpty() ? 0 : 2);
    }
}
