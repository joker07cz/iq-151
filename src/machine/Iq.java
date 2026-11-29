/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */
package machine;

import gui.JIQScreen;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.FileInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Timer;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;
import gui.Debugger;
import gui.JIQ151;
import java.util.Arrays;
import javax.swing.JLabel;


/**
 *
 * @author Administrator
 */
public class Iq extends Thread 
 implements MemIoOps, NotifyOps, Pio8255Notify {
    
    public JIQScreen scr;
    private BufferedImage img;
    int col0=0;int col1=255+256*255+65536*255;
    int sirka=560;int vyska=272;
    int ofsx=20;int ofsy=8;
    private byte chars[];
    private byte vm[][];
    private Config cfg;
    private Keyboard key;
    public Memory mem;
    private Timer tim;
    private IqTimer task;
    public  Clock clk;
    public I8085 cpu;
    private Pic ic;
    private Pio8255 pio;
    private Tape tap;
    private Grafik graf;
    private SDRom sdrom;
    public Io8272 floppyCtrl;
    private Debugger deb;
    private JIQ151 frame;
    public static long nSpeedPercent=0;
    public int nSpeedPercentUpdateMaxCycles=50;
    public int nSpeedPercentUpdateDec=nSpeedPercentUpdateMaxCycles;
    public long nLastSeen=System.currentTimeMillis()-1;
    public Sound snd;
    public int nAutoRunBreakAddress=0;
    public boolean bResetInProgress=false;
    
    public static long lLastOut=0;
    public static long lTimeHelp=0;

    
    int lastchar=0;
		
    private boolean paused;
    private int port80;
    private boolean khz1;
    private boolean zobrgr;
    private boolean tapein;
    private boolean tapeo, tapeout;
    private boolean tapestart = false;
    private boolean tapeinv = true;
    private final int[] vm64 = new int[2048];
    private final int[] znsada = new int[1024];
    private final int[] znsadainv = new int[1024];
    private final int[] dstg = new int[1024];
    private final int[] dstg64 = new int[2048];
    public JLabel lblLed=null;
    public FloppyData floppyA=new FloppyData();
    public FloppyData floppyB=new FloppyData();
    
    public boolean bSav=false;
    public boolean bAutoRunAfterReset;
    
    int nSpeed=2;
    private volatile boolean bIntScaled=false;
    private int nIntAcc=0;
    // Uzamyka jeden tik ms20(); stopEmulation() pocka, az dobehne rozdelany tik,
    // takze snapshot ani zmena stavu nikdy nebezi soubezne s CPU.
    private final ReentrantLock tickLock = new ReentrantLock();
    // BR (F6) se z vlakna GUI jen pozada a INT 5 vyvola emulacni vlakno na zacatku tiku,
    // aby se Pic.irr menil vzdy jen z jednoho vlakna.
    private final AtomicBoolean breakRequested = new AtomicBoolean(false);
    
    public Iq() {                
        img = new BufferedImage(sirka, vyska, BufferedImage.TYPE_BYTE_BINARY);
        cfg = new Config();
        utils.Config.LoadConfig();
        cfg.setMain((byte)utils.Config.mainmodule);
        cfg.setGrafik(utils.Config.grafik);
        cfg.setSDRom(utils.Config.sdrom);
        cfg.setSDRomAutorun(utils.Config.sdromautorun);
        cfg.setFelAutorun(utils.Config.felautorun);
        cfg.setAmosAutorun(utils.Config.amosautorun);
        cfg.setMem64(utils.Config.mem64);
        cfg.setVideo((byte)utils.Config.video64);
        cfg.setMonitor((byte)utils.Config.monitor);
        cfg.setAudio(utils.Config.audio);
        cfg.setDisc2(utils.Config.bDisc2);
        cfg.setSmartKbd(utils.Config.smartkeyboard);
        mem = new Memory(cfg);
        chars = mem.getChars();
        vm = mem.getVRam();
        tim = new Timer("IQclock");
        clk = new Clock();
        cpu = new I8085(clk, this, this);
        ic = new Pic();
        ic.setCPU(cpu);
        pio = new Pio8255(this);
        key = new Keyboard();
        key.setMachine(this);
        key.setPic(ic);
        graf = new Grafik();
        graf.Init();
        snd = new Sound();
        snd.setEnabled(cfg.getAudio());
        snd.init();        
        sdrom=null;
        if(cfg.getSDRom()){
         sdrom = new SDRom(this);
        }        
        if (cfg.disc2) {
            floppyCtrl = new Io8272(this);
            floppyCtrl.I8272reset();
        } else {
            floppyCtrl = null;
        }
        tap = new Tape(this);
        
        paused = true;

    }
    
     public void setDebugger(Debugger indeb){
        deb=indeb;
    }
     
     public void setFrame(JIQ151 inJIQ){
        frame=inJIQ;
    }
     
    public int getSpeed(){
     return nSpeed;
    }

    /** true = INT 6 (50 Hz) chodi v emulovanem case, tedy se Speed zrychluje i on;
     *  false = INT 6 chodi v realnem case (jednou za 20 ms tick). */
    public void setIntScaled(boolean b){
     bIntScaled=b;
     nIntAcc=0;
    }

    public void setSpeed(int inSpeed){
     nSpeed=inSpeed;
    }
    
    public Debugger getDebugger(){
        return deb;
    }
    
    public SDRom getSDRom(){
        return sdrom;
    }

    public void setSDRomLED(JLabel inLed){
        lblLed=inLed;
        if(sdrom!=null){
         sdrom.setLED(lblLed);
        }
    }
    
    public void setConfig(Config c) {
        if (!cfg.equals(c)) {
            cfg = c;
            Reset(false);
        }
    }
    
    public Config getConfig() {
        return cfg;
    } 
    
    public byte[][] getVideoMemory(){
        return vm;
    }
    
    public void setScreen(JIQScreen screen) {
        scr = screen;
    }
   
    public BufferedImage getImage() {
        return img;
    }
    
    public Keyboard getKeyboard() {
        return key;
    }
    
    public void clearScreen() {
        for (int i=0; i<vyska; i++){
         for(int j=0; j<sirka; j++){
          img.setRGB(j, i, col0);   
         }    
        }
    }
    
    public final void Reset(boolean dirty) {
        if (!bResetInProgress) {
            //vice, nez 1 nesmi byt reset spusten
            bResetInProgress = true;
            stopEmulation();
            if (cfg.getSDRom()) {
                if (sdrom != null) {
                    sdrom.stopThread();
                }
                sdrom = new SDRom(this);
                sdrom.setLED(lblLed);
                sdrom.start();
            }
            if (cfg.disc2) {
                if (floppyCtrl == null) {
                    floppyCtrl = new Io8272(this);
                    floppyCtrl.I8272reset();
                }
            } else {
                floppyCtrl = null;
            }
            mem.Reset(dirty);
            if (zobrgr) {
                Arrays.fill(graf.GVRam, (byte) 0);
            }
            port80 = 0;
            mem.setBootstrap(true);
            clk.reset();
            ic.Reset();
            breakRequested.set(false);
        
            cpu.reset();
            pio.Reset();
            key.Reset();
            // pro zrychlení vykreslování se potřebuju zbavit BYTE u chars
            // a připravit tabulky s adresama
            for (int i = 0; i < 1024; i++) {
                znsada[i] = (chars[i] & 255);
                znsadainv[i] = 255 - znsada[i];
                dstg[i] = 2 * (i & 0x1f) + ((i >> 5) * 512);
                dstg64[i] = (i & 0x3f) + ((i >> 6) * 512);
                dstg64[i + 1024] = dstg64[i] + 8192;
            }

            //nastaveni Autorun SDROM
        if ((cfg.getSDRom()) && (cfg.getSDRomAutorun())) {
            if (bAutoRunAfterReset) {
                //smazu predchozi BP, pokud ho nebylo dosazeno
                cpu.setBreakpoint(nAutoRunBreakAddress, false);
            }
            if (cfg.getMain() == 1) {
                //Basic 6
                nAutoRunBreakAddress = 0xccd4;
            } else {
                if (cfg.getMain() == 2) {
                    //Basic G
                    nAutoRunBreakAddress = 0xcd79;
                } else {
                    //Monitor
                    nAutoRunBreakAddress = 0xf1ce;
                }
            }
            cpu.setBreakpoint(nAutoRunBreakAddress, true);
            bAutoRunAfterReset = true;
        }          
   
            applyAudioConfig();
            startEmulation();
            bResetInProgress = false;
        }
    }
    
    /** Zapne nebo vypne zvuk podle konfigurace. Nemeni stav stroje, takze nevyzaduje Reset;
     *  volat s pozastavenou emulaci. */
    public void applyAudioConfig() {
        cpu.nAudioStatesNextCycleCorrection = 0;
        cpu.nStartAudioTStates = clk.getTstates();
        if ((snd.isEnabled()) && (!cfg.getAudio())) {
            //musim disablovat audio
            snd.setEnabled(cfg.getAudio());
            snd.deinit();
        } else {
            if ((!snd.isEnabled()) && (cfg.getAudio())) {
                //musim spustit audio
                snd.setEnabled(cfg.getAudio());
                snd.init();
            }
        }
    }

    public synchronized void startEmulation() {
        if (frame != null) {
            frame.setPauseIcon(true);
        }
        if (!paused)
            return;

        checkRecordingSplit();
        Replay rp = play;
        if (rp != null && stateChecksum() != rp.pauseChecksum) {
            finishPlayback("Přehrávání ukončeno: stav stroje byl změněn mimo záznam (debugger, snapshot, Reset...).", true, false);
        }
        paused = false;

        task = new IqTimer(this);
        tim.scheduleAtFixedRate(task, 20, 20);
        updateTitle();
       }

    private String strSpeedTitle = "";

    /** Titulek okna: rychlost emulace, pri pauze [PAUSED], a znacky [REC] / [PLAY]. */
    private void updateTitle() {
        if (frame == null) {
            return;
        }
        final String t = "jIQ151 - " + (paused ? "[PAUSED]" : strSpeedTitle)
                + (rec != null ? " [REC]" : "") + (play != null ? " [PLAY]" : "");
        javax.swing.SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                frame.setTitle(t);
            }
        });
    }
    
    public void stopEmulation() {
        boolean wasRunning;
        synchronized (this) {
            if (frame != null) {
                frame.setPauseIcon(false);
            }
            key.StopPasteFromClipboard();
            wasRunning = !paused;
            if (wasRunning) {
                paused = true;
                task.cancel();
            }
        }
        // Cekani je zamerne mimo synchronized, aby se nezablokovalo s vlaknem tiku,
        // ktere muze v CPU zavolat stopEmulation() (breakpoint).
        if (wasRunning) {
            updateTitle();
            waitForTickEnd();
            Recording.Writer w = rec;
            if (w != null) {
                w.pauseChecksum = stateChecksum();
            }
            Replay rp = play;
            if (rp != null) {
                rp.pauseChecksum = stateChecksum();
            }
        }
    }

    private void waitForTickEnd() {
        if (tickLock.isHeldByCurrentThread()) {
            return;                     // volano z emulacniho vlakna (breakpoint)
        }
        try {
            // casove omezeno: tik muze viset v modalnim dialogu debuggeru
            if (tickLock.tryLock(500, TimeUnit.MILLISECONDS)) {
                tickLock.unlock();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Pozadavek na INT 5 (BR/F6) z vlakna GUI; vyvola se na zacatku nasledujiciho tiku. */
    public void requestBreak() {
        breakRequested.set(true);
    }
    
    public boolean isPaused() {
        return paused;
    }
    
    public void ms20() {
        tickLock.lock();
        try {
            ms20Tick();
        } finally {
            tickLock.unlock();
        }
    }

    private void ms20Tick() {
        //aktualizuji rychlost emulace
        long nNowSeen=System.currentTimeMillis();
        if((nNowSeen-nLastSeen)>0){
         nSpeedPercent=nSpeedPercent+(int)(200000/(nNowSeen-nLastSeen));
        }
        nLastSeen=nNowSeen;
        nSpeedPercentUpdateDec--;
        //je treba zobrazit - prumer z 30 po sobe jdoucich hodnot + 20x predchozi zobrazena hodnota (aby byly zmeny plynulejsi)
        if(nSpeedPercentUpdateDec<=0){
         nSpeedPercentUpdateDec=nSpeedPercentUpdateMaxCycles;
         //zaokrouhleni nahoru
         nSpeedPercent=((nSpeedPercent/(10*nSpeedPercentUpdateMaxCycles))+7)/10;
         strSpeedTitle = (nSpeed*nSpeedPercent)/2 + "%";
         updateTitle();
         nSpeedPercent=2000*nSpeedPercent;
         nSpeedPercentUpdateDec-=20;
        }
        
        if (paused) 
            return;

        if (breakRequested.getAndSet(false) && play == null) {
            recordFrameEnd(Recording.TERM_INT5);
            ic.assertInt(5);
            addPendingRewindPoint();
        }
        
        if((snd.isEnabled()&&(nSpeed==2))){
             snd.switchBuffers();
             snd.setDataReady();
            }
        
        if (play != null) {
            replayTick();
            redrawScreen();
            return;
        }

        final boolean intScaled = bIntScaled;
        if (!intScaled) {
            recordFrameEnd(Recording.TERM_INT6);
            ic.assertInt(6);
            addPendingRewindPoint();
        }
       for (int rychl = 0; rychl < nSpeed; rychl++) { 
        if (intScaled) {
            // jedno INT na 2 pruchody (1x = nSpeed 2 = beze zmeny oproti realnemu casu)
            if (nIntAcc <= 0) {
                recordFrameEnd(Recording.TERM_INT6);
                ic.assertInt(6);
                addPendingRewindPoint();
                nIntAcc += 2;
            }
            nIntAcc--;
        }
        for (int t = 0; t < 20; t++) {               // half period of 1kHz
            if (!paused) {
                cpu.execute(clk.getTstates() + 1024); // is 1024 of 2MHz Tstates
                khz1 = !khz1;
                if (khz1) {
                    tapeout = tapeo;
                }
            }

        }
       }
                

        redrawScreen();
    }

    /** Prekresli celou obrazovku z videopameti. Volano kazdych 20 ms z ms20()
     *  a take po nacteni snapshotu, kdy emulace muze byt pozastavena. */
    public void redrawScreen() {
// zjisti jestli se má zobrazovat grafika        
        zobrgr=graf.Enabled&&graf.ShowGR&&cfg.grafik;
        
        if (cfg.getVideo()==cfg.VIDEO32) {
// VIDEO 32
            int b; int a;int dst;boolean inver;
            for(int ad=0; ad<1024; ad++) {
              b = vm[0][ad]& 0xff;
              if (b>127){inver=true;b&=127;}else{inver=false;}
              vlozdovram32(ad,b*8,inver);
                        }
         }  //video32
        else {   
// Video64
            int b;boolean inver;boolean druhy=false;
            for(int ad=0; ad<256; ad++) {
                 vm64[ad]=vm[0][ad]& 0xff;   
                 vm64[ad+256]=vm[0][ad+256]& 0xff; 
                 vm64[ad+512]=vm[0][ad+512]& 0xff; 
                 vm64[ad+768]=vm[0][ad+768]& 0xff;
                 vm64[ad+1024]=vm[1][ad]& 0xff; 
                 vm64[ad+1280]=vm[1][ad+256]& 0xff; 
                 vm64[ad+1536]=vm[1][ad+512]& 0xff; 
                 vm64[ad+1792]=vm[1][ad+768]& 0xff; 
                }
            boolean zdvoj=false;
            for(int ad=0; ad<2048; ad++) {
              if ((ad&63)==0){zdvoj=false;}  
              b = vm64[ad];
              if (b>127){b&=127;inver=true;}else{inver=false;}
//              zde test na zdvojování!!!
              if (b==127){b=32;}
              if (b==124){b=32;}
              if(!zdvoj) {
                      vlozdovram64(ad,b*8,inver);
                         }
               else { //na liché pozici nedělat nic
                  if (!druhy){
                          int aa=vm64[ad-1];
                          if ((aa&127)==127){aa=vm64[ad];}
                          if (aa>127){aa&=127;inver=true;}else{inver=false;}
                          if ((aa==124)||(aa==13)){zdvoj=false;vlozdovram64(ad,256,inver);}
                          else {vlozdovram64zdv(ad,aa*8,inver);druhy=true; }
                             }
                  else{druhy=false;}
                    }
                 b = vm64[ad]&127;
                 if (b==127){zdvoj=cfg.V64ena32;
                             if((ad&1)==1){druhy=true;vlozdovram64zdv(ad,256,inver);}
                            }
                 } //for
        }  //video64


// a překreslit celou plochu        
        if (scr != null) {
            scr.repaint();
        }
        
    }
 
   private void vlozdovram32(int adl,int src,boolean inverl) {
       int a;int b;int c;
       int dst=dstg[adl];
       b=(adl>>5)*8+ofsy;
       for(int ii=0; ii<8; ii++) {
        a=(adl&31)* 16+ofsx;   
        if(inverl){ c = znsadainv[src++];}
          else{ c = znsada[src++];}
        if ((c&128)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&64)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&32)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&16)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&8)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&4)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&2)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&1)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a, b, col1);}
        a=(adl&31)* 16+ofsx;
        //grafik
        if (zobrgr){
          c=graf.GVRam[dst++];
          if ((c&128)== 128){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&64)== 64){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&32)== 32){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&16)== 16){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&8)== 8){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&4)== 4){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&2)== 2){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&1)== 1){img.setRGB(a, b, col1);}
          a+=1;
          c=graf.GVRam[dst];
          if ((c&128)== 128){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&64)== 64){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&32)== 32){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&16)== 16){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&8)== 8){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&4)== 4){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&2)== 2){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&1)== 1){img.setRGB(a, b, col1);}
          dst+=63;
         }
         b+=1;
        }
    }
   
      private void vlozdovram64zdv(int adl,int src,boolean inverl) {
       int a;int b;int c;
       int dst=dstg64[adl];
       b=(adl>>6)*8+ofsy;
       for(int ii=0; ii<8; ii++) {
        a=(adl&63)* 8+ofsx;   
        if(inverl){ c = znsadainv[src++];}
          else{ c = znsada[src++];}
        if ((c&128)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&64)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&32)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&16)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&8)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&4)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&2)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a++, b, col1);}
        if ((c&1)== 0){img.setRGB(a++, b, col0);img.setRGB(a++, b, col0);}
        else{img.setRGB(a++, b, col1);img.setRGB(a, b, col1);}
        a=(adl&63)* 8+ofsx;
        //grafik
        if (zobrgr){
          c=graf.GVRam[dst++];
          if ((c&128)== 128){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&64)== 64){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&32)== 32){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&16)== 16){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&8)== 8){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&4)== 4){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&2)== 2){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&1)== 1){img.setRGB(a, b, col1);}
          a+=1;
          if ((adl&63)!=63) {
          c=graf.GVRam[dst];
          if ((c&128)== 128){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&64)== 64){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&32)== 32){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&16)== 16){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&8)== 8){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&4)== 4){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&2)== 2){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&1)== 1){img.setRGB(a, b, col1);}
          }  // test poslední znak
          dst+=63;
         }
         b+=1;
        }
    } 
   
    private void vlozdovram64(int adl,int src,boolean inverl) {
       int a;int b;int c;
       int dst=dstg64[adl];
       b=(adl>>6)*8+ofsy;
       for(int ii=0; ii<8; ii++) {
        a=(adl&63)* 8+ofsx;   
        if(inverl){ c = znsadainv[src++];}
          else{ c = znsada[src++];}
        if ((c&128)== 0){img.setRGB(a++, b, col0);}else{img.setRGB(a++, b, col1);}
        if ((c&64)== 0){img.setRGB(a++, b, col0);} else{img.setRGB(a++, b, col1);}
        if ((c&32)== 0){img.setRGB(a++, b, col0);} else{img.setRGB(a++, b, col1);}
        if ((c&16)== 0){img.setRGB(a++, b, col0);} else{img.setRGB(a++, b, col1);}
        if ((c&8)== 0){img.setRGB(a++, b, col0);}  else{img.setRGB(a++, b, col1);}
        if ((c&4)== 0){img.setRGB(a++, b, col0);}  else{img.setRGB(a++, b, col1);}
        if ((c&2)== 0){img.setRGB(a++, b, col0);}  else{img.setRGB(a++, b, col1);}
        if ((c&1)== 0){img.setRGB(a, b, col0);}  else{img.setRGB(a, b, col1);}
        a=(adl&63)* 8+ofsx;
        
        //grafik
        if (zobrgr){
          c=graf.GVRam[dst];
          if ((c&128)== 128){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&64)== 64){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&32)== 32){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&16)== 16){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&8)== 8){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&4)== 4){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&2)== 2){img.setRGB(a, b, col1);}
          a+=1;
          if ((c&1)== 1){img.setRGB(a, b, col1);}
          a+=1;
          dst+=64;
         }
         //vymazat případné zdvojené znaky za řádkem - ToMi zakomentovano, maze posledni sloupec u Video64
         //if ((adl&63)==63){for (int kk=0;kk<8;kk++){img.setRGB(a++, b, col0);}}
         b+=1;
        }
    }

    
    
    @Override
    public void run() {
        startEmulation();
 
        boolean forever = true;
        while(forever) {
            try {
                sleep(Long.MAX_VALUE);
            } catch (InterruptedException ex) {
                Logger.getLogger(Iq.class.getName()).log(Level.SEVERE, null, ex);
            }
        }        
    }

    @Override
    public int fetchOpcode(int address) {
//        System.out.println(String.format("PC: %04X", address));
        clk.addTstates(4);
        if (cpu.isIntAck())
                return ic.getIntAckCycle();
        int opcode = mem.readByte(address) & 0xff;
        return opcode;
    }

    @Override
    public int peek8(int address) {
        clk.addTstates(3);
        int value = mem.readByte(address) & 0xff;
        return value;
    }

    @Override
    public void poke8(int address, int value) {
//        System.out.println(String.format("Poke: %04X,%02X (%04X)", address,value,cpu.getRegPC()));
           boolean bExe=true;
       
        if(utils.Config.bBP6){
        //memorywrite BP
         if(utils.Config.nBP6Address==address){
            stopEmulation();
            int bpAdd=cpu.getRegPC()-1;
            cpu.setRegPC(bpAdd);         
            getDebugger().showDialog();
            cpu.bMemBP=true; //ukonci provadeni instrukci
            bExe=false;
         }
        }
        if(bExe){
         clk.addTstates(3);
         mem.writeByte(address, (byte) value);
        }
    }

    @Override
    public int peek16(int address) {
        clk.addTstates(6);
        if (cpu.isIntAck()) {
            cpu.setRegPC((cpu.getRegPC()-2) & 0xffff); // correct PC+2 during CALL 
            return ic.getIntAckCycle();
        }
        int lsb = mem.readByte(address) & 0xff;
        address = (address+1) & 0xffff;
        return ((mem.readByte(address) << 8) & 0xff00 | lsb);
    }

    @Override
    public void poke16(int address, int word) {
        clk.addTstates(6);
        mem.writeByte(address, (byte) word);
        address = (address+1) & 0xffff;
        mem.writeByte(address, (byte) (word >>> 8));
    }

    @Override
    public int inPort(int port) {
        Replay rp = play;
        if (rp != null) {
            return replayIn(rp, port);
        }
        int value = inPortDevice(port);
        Recording.Writer w = rec;
        if (w != null) {
            w.logIn(port, value);
        }
        return value;
    }

    private int inPortDevice(int port) {
        int rVal=0xff;
        clk.addTstates(4);
        port &= 0xff;       
        switch (port) {
            case 0x84:
                return pio.CpuRead(pio.PP_PortA);
            case 0x85:
                return pio.CpuRead(pio.PP_PortB);
            case 0x86:
                return pio.CpuRead(pio.PP_PortC);
            case 0x87:
                return pio.CpuRead(pio.PP_CWR);
            case 0x88:
                return ic.readPortA0();
            case 0x89:
                return ic.readPortA1(); 
            case 0xAA:
            case 0xAB:                      
                   if(cfg.disc2){
                       rVal=floppyCtrl.I8272in(port);
                   }
                   return rVal;
            case 0xAC:  
                   rVal=0;
                   if(cfg.disc2){                      
                      rVal=(floppyCtrl.dis2mnt==true ? 1 : 0);
                   }
                   return rVal;
            case 0xD4:
                if (cfg.grafik) {
                    return graf.rpD4();
                } else {
                    return 0xFF;
                }
                         
            case 0xF8:
                if (cfg.getSDRom()) {
                    rVal=sdrom.getPio().CpuRead(sdrom.getPio().PP_PortA);
                    sdrom.yield();
                }
                return rVal;
            case 0xF9:
                if (cfg.getSDRom()) {
                    rVal=sdrom.getPio().CpuRead(sdrom.getPio().PP_PortB);
                }
                return rVal;
            case 0xFA:
                if (cfg.getSDRom()) {  
                    rVal = sdrom.getPio().CpuRead(sdrom.getPio().PP_PortC);                    
                    sdrom.yield();
                }
                return rVal;
            case 0xFB:
                if (cfg.getSDRom()) {
                    rVal=sdrom.getPio().CpuRead(sdrom.getPio().PP_CWR);
                }
                return rVal;
            case 0xFC:
            case 0xFD:
            case 0xFE:
            case 0xFF:
                if (cfg.getVideo()==cfg.VIDEO64){return 0xFE;}
                else{return 0xff;}
        }
                
        return 0xff;
    }

    @Override
    public void outPort(int port, int value) {
        clk.addTstates(4);
        if (play != null && ((port & 0xff) == 0xAB || ((port & 0xff) >= 0xF8 && (port & 0xff) <= 0xFB))) {
            return;             // pri prehravani se disketa a SD-ROM neovladaji
        }
        port &= 0xff;       
        switch (port) {
            case 0x80:
                port80 = value;
                mem.setBootstrap((value & 0x01)==0);
                break;
            case 0x84:
                pio.CpuWrite(pio.PP_PortA, value);
                break;
            case 0x85:
                pio.CpuWrite(pio.PP_PortB, value);
                break;
            case 0x86:
                pio.CpuWrite(pio.PP_PortC, value);
                //obsluha zvuku
                if(snd.isEnabled()){
                    snd.fillBuffer.putToBuffer((value & 0x08)!=0);                 
                }
                break;
            case 0x87:                
                //obsluha zvuku v pripade, ze je port C nastavovan pres port CWR                
                int nCorrected = value & 0x8f;
                if ((nCorrected == 6) || (nCorrected == 7)) {
                    if (snd.isEnabled()) {
                        snd.fillBuffer.putToBuffer((value & 0x01) != 0);
                    }
                } else {
                    pio.CpuWrite(pio.PP_CWR, value);
                }

                break;
            case 0x88:
                ic.writePortA0(value);
                break;
            case 0x89:
                ic.writePortA1(value);
                break;
            case 0xAB:
                   if(cfg.disc2){
                      floppyCtrl.I8272out(port,(byte)value);
                   }
                   break;
            case 0xAC:
                 if (cfg.disc2) {
                    if ((value & 1) == 1) {
                        mem.mountDisc2();
                        floppyCtrl.dis2mnt = true;
                    }
                 }
                  break;
            case 0xEC:
                mem.SwitchAmos(value & 0x03);
                break;
            case 0xED:
                mem.SwitchAmos(value & 0x03);
                break;    
            case 0xEE:
                mem.SwitchAmos(value & 0x03);
                break;    
            case 0xEF:
                mem.SwitchAmos(value & 0x03);
                break;    
            case 0xD0:
                graf.D0 = value;
                break;
            case 0xD1:
                graf.D1 = value;
                break;
            case 0xD2:
                graf.wpD2 (value);
                break;
            case 0xD3:
                graf.wpD3(value);
                break;    
            case 0xD4:
                graf.wpD4(value);
                break; 
            case 0xF8:
                if (cfg.getSDRom()) {
                    sdrom.getPio().CpuWrite(sdrom.getPio().PP_PortA, value); 
                    sdrom.yield();
                }
                break;
            case 0xF9:
                if (cfg.getSDRom()) {
                    sdrom.getPio().CpuWrite(sdrom.getPio().PP_PortB, value);
                    sdrom.yield();
                }
                break;
            case 0xFA:
                if (cfg.getSDRom()) {
                    sdrom.getPio().CpuWrite(sdrom.getPio().PP_PortC, value);                    
                    sdrom.yield();
                }
                break;
            case 0xFB:
                if (cfg.getSDRom()) {
                    if (value == 180) {
                        //zmena smeru toku dat, musim pockat na dokonceni prace sdrom
                        while (sdrom.bSdromIn) {
                            sdrom.yield();
                        }
                    }
                    sdrom.getPio().CpuWrite(sdrom.getPio().PP_CWR, value);                                       
                    if (value == 129) {
                        //zmena smeru toku dat, musim pockat na dokonceni prace sdrom
                        while (!sdrom.bSdromIn) {
                            sdrom.yield();
                        }
                    }
                    //pokud prijde postupne 14 a pak 13, tak chce IQ ukladat bajt
                    if ((!bSav) && (value == 14)) {
                        bSav = true;
                    } else {
                        if ((bSav)&&(value == 13)) {
                            //ukladani z IQ do SDROM 
                            if (sdrom.itrInter==null){
                                sdrom.newInterrupt();
                                sdrom.startInterrupt();
                            }else{
                                if (sdrom.itrInter.isFinished()) {
                                 sdrom.newInterrupt();
                                 sdrom.startInterrupt(); 
                                }
                            }
                            
                        } else {
                            bSav = false;
                        }
                    }

                }
                break;

            case 0xFC:
            case 0xFD:
            case 0xFE:
            case 0xFF:
                if (cfg.getVideo()==cfg.VIDEO64){
                int aa=value&1;
                if (aa==0){cfg.V64ena32=false;}
                  else{cfg.V64ena32=true;}
                   }
                break;
            default:
                break;
        }
    }

    @Override
    public int atAddress(int address, int opcode) {
//        System.out.println(String.format("bp: %04X,%02X", address,opcode));
        return opcode;
    }

    @Override
    public boolean inSerial() {
        return false;
    }

    @Override
    public void outSerial(boolean sod) {
    }

    @Override
    public void execDone() {
    }

    //////////////////////////////////////////////////////////////////////
    
    @Override
    public void OnCpuWriteA() {
        
    }

    @Override
    public void OnCpuWriteB() {
        
    }

    @Override
    public void OnCpuWriteC() {
        if (pio==null) return;
        tapeo = pio.PeripheralReadBit(pio.PP_PortC, 0);        
        if (tapestart != pio.PeripheralReadBit(pio.PP_PortC, 1)) {
            tapestart = pio.PeripheralReadBit(pio.PP_PortC, 1);
            if (tapestart) { tap.tapeStart(); }
            else           { tap.tapeStop(); }
        }
    }

    @Override
    public void OnCpuWriteCL() {

    }
    
    @Override
    public void OnCpuWriteCH() {
        
    }

    @Override
    public void OnCpuWriteCWR(int value) {
        
    }

    @Override
    public void OnCpuReadA() {
        pio.PeripheralWriteByte(pio.PP_PortA, 
         key.readKeyboardPortA(pio.PeripheralReadByte(pio.PP_PortB)));
    }

    @Override
    public void OnCpuReadB() {
        pio.PeripheralWriteByte(pio.PP_PortB, 
         key.readKeyboardPortB(pio.PeripheralReadByte(pio.PP_PortA)));      
    }

    @Override
    public void OnCpuReadC() {
        
    }

    @Override
    public void OnCpuReadCL() {
        
    }

    @Override
    public void OnCpuReadCH() {
        if (tapestart) {
            pio.PeripheralChangeBit(pio.PP_PortC, 7, tapein);            
            pio.PeripheralChangeBit(pio.PP_PortC, 6, false);            
            pio.PeripheralChangeBit(pio.PP_PortC, 5, khz1);            
            pio.PeripheralChangeBit(pio.PP_PortC, 4, false);            
        }
        else {
            pio.PeripheralChangeBit(pio.PP_PortC, 7, !key.isFB());
            pio.PeripheralChangeBit(pio.PP_PortC, 6, !key.isFA());
            pio.PeripheralChangeBit(pio.PP_PortC, 5, !key.isCtrl());
            pio.PeripheralChangeBit(pio.PP_PortC, 4, !key.isShift());
        }
    }

    void setTapeIn(boolean readSample) {
        tapein = readSample ^ tapeinv;
    }

    boolean getTapeOut() {
        return tapeout ^ khz1;
    }

    public void openLoadTape(String canonicalPath) {
        tap.openLoadTape(canonicalPath);
    }

    public void openSaveTape(String canonicalPath) {
        tap.openSaveTape(canonicalPath);
    }

    public void setTapeMode(boolean record) {
        tap.setTapeMode(record);
    }

    public void shutdownCleanup() {
        stopRecording();
        tap.closeCleanup();
    }

    public void setTapeInvert(boolean inverted) {
        tapeinv = inverted;
    }

    // ========================================================================
    //  Snapshoty .isn (signatura "ISN") - obdoba .osn z emulatoru Ondry.
    //
    //  Uklada se: CPU i8080/8085, cela RAM (64 KB), VRAM, stav prepinani
    //  pameti, 8255, 8259, latch portu 0x80, magnetofonove priznaky a modul
    //  Grafik. Neuklada se SD-ROM (emulovana ATmega ve vlastnim vlakne),
    //  radic Disc2 s obrazy disket, poloha pasky ani zvukovy buffer.
    //
    //  T-stavy ani nSpeed se neukladaji - jsou to volne bezici citac,
    //  resp. uzivatelska preference okna, ne stav stroje.
    // ========================================================================

    private static final int ISN_VERSION = 1;

    private String strLastSnapshotError = "";

    public String getLastSnapshotError() {
        return strLastSnapshotError;
    }

    /** Blok konfigurace modulu, ktery se uklada do hlavicky snapshotu. */
    private byte[] snapshotConfigBlock() {
        return new byte[] {
            cfg.getMain(),
            cfg.getMonitor(),
            cfg.getVideo(),
            (byte) (cfg.getMem64() ? 1 : 0),
            (byte) (cfg.getGrafik() ? 1 : 0),
            (byte) (cfg.getSDRom() ? 1 : 0),
            (byte) (cfg.getDisc2() ? 1 : 0),
            (byte) (cfg.getAudio() ? 1 : 0),
            (byte) (cfg.getSmartKbd() ? 1 : 0),
            (byte) (cfg.V64ena32 ? 1 : 0)
        };
    }

    private static String mainModuleName(int b) {
        switch (b) {
            case 0:  return "žádný";
            case 1:  return "BASIC6";
            case 2:  return "BASIC G";
            case 3:  return "AMOS";
            default: return "?";
        }
    }

    private static String monitorName(int b) {
        switch (b) {
            case 10: return "standardní";
            case 11: return "disassembler";
            case 12: return "CP/M Komenium";
            case 13: return "CP/M Felicie";
            default: return "?";
        }
    }

    private static void diff(StringBuilder sb, String what, String inFile, String current) {
        if (!inFile.equals(current)) {
            sb.append("    ").append(what).append(": snapshot = ").append(inFile)
              .append(", nastaveno = ").append(current).append('\n');
        }
    }

    private static String onOff(int b) {
        return b != 0 ? "zapnuto" : "vypnuto";
    }

    /** Porovna konfiguraci ze snapshotu s aktualni. Vraci null pri shode,
     *  jinak citelny seznam rozdilu pro uzivatele. */
    private String checkSnapshotConfig(byte[] fileCfg) {
        byte[] cur = snapshotConfigBlock();
        StringBuilder sb = new StringBuilder();

        diff(sb, "Hlavní modul", mainModuleName(fileCfg[0]), mainModuleName(cur[0]));
        diff(sb, "Monitor", monitorName(fileCfg[1]), monitorName(cur[1]));
        diff(sb, "Video", fileCfg[2] == cfg.VIDEO64 ? "Video64" : "Video32",
                          cur[2] == cfg.VIDEO64 ? "Video64" : "Video32");
        diff(sb, "Paměť", fileCfg[3] != 0 ? "64 kB" : "32 kB", cur[3] != 0 ? "64 kB" : "32 kB");
        diff(sb, "Grafik", onOff(fileCfg[4]), onOff(cur[4]));
        diff(sb, "SD-ROM", onOff(fileCfg[5]), onOff(cur[5]));
        diff(sb, "Disc2", onOff(fileCfg[6]), onOff(cur[6]));
        // Zvuk a smart klavesnice (bajty 7 a 8) se neporovnavaji: stav stroje neovlivnuji.
        // Zdvojovani ve Video64 (bajt 9) neni konfigurace, ale stav modulu dany zapisem na porty FC-FF;
        // pri nacteni se nastavi podle snapshotu.

        return sb.length() == 0 ? null : sb.toString();
    }

    private static void write16(BufferedOutputStream fOut, int word) throws IOException {
        fOut.write(word & 0xff);
        fOut.write((word >>> 8) & 0xff);
    }

    private static int read8(BufferedInputStream fIn) throws IOException {
        int b = fIn.read();
        if (b < 0) {
            throw new EOFException("Neočekávaný konec snapshotu");
        }
        return b;
    }

    private static int read16(BufferedInputStream fIn) throws IOException {
        int lo = read8(fIn);
        return lo | (read8(fIn) << 8);
    }

    // ---- rychly slot (Ctrl+F8 / Ctrl+F9) ---------------------------------------
    //
    // Jeden pevne dany soubor v adresari pro docasne soubory. Prezije
    // vypnuti a zapnuti emulatoru, restart pocitace uz nutne ne - coz je
    // presne to, co se od rychleho slotu ceka.

    private String strQuickSlotPath = null;

    public String getQuickSlotPath() {
        if (strQuickSlotPath == null) {
            String tmp = System.getProperty("java.io.tmpdir");
            if (tmp == null || tmp.isEmpty()) {
                tmp = ".";
            }
            if (!tmp.endsWith(File.separator)) {
                tmp += File.separator;
            }
            strQuickSlotPath = tmp + "jiq151-quickslot.isn";
        }
        return strQuickSlotPath;
    }

    /** Rychle ulozeni do pevneho slotu; predchozi obsah se prepise. */
    public boolean quickSave() {
        return saveSnapshot(getQuickSlotPath());
    }

    /** Rychle nacteni z pevneho slotu. */
    public boolean quickLoad() {
        if (!new File(getQuickSlotPath()).exists()) {
            strLastSnapshotError = "Rychlý slot je zatím prázdný – nejdřív uložte stav klávesami Ctrl+F8.";
            return false;
        }
        return loadSnapshot(getQuickSlotPath());
    }

    /** Zapise snapshot do proudu (signatura, verze, konfigurace, CPU, periferie, pamet). */
    private void writeSnapshot(BufferedOutputStream fOut) throws IOException {
        // signatura + verze
        fOut.write('I');
        fOut.write('S');
        fOut.write('N');
        fOut.write(ISN_VERSION);

        // konfigurace modulu
        fOut.write(snapshotConfigBlock());

        // CPU i8080/8085
        int af = cpu.getRegAF();
        fOut.write((af >>> 8) & 0xff);          // A
        fOut.write(af & 0xff);                  // F
        fOut.write(cpu.getRegB());
        fOut.write(cpu.getRegC());
        fOut.write(cpu.getRegD());
        fOut.write(cpu.getRegE());
        fOut.write(cpu.getRegH());
        fOut.write(cpu.getRegL());
        write16(fOut, cpu.getRegSP());
        write16(fOut, cpu.getRegPC());
        write16(fOut, cpu.getMemPtr());
        fOut.write(cpu.getRegSim());
        int cpuFlags = 0;
        if (cpu.isPendingEI())  { cpuFlags |= 1; }
        if (cpu.isActiveInt())  { cpuFlags |= 2; }
        if (cpu.isHalted())     { cpuFlags |= 4; }
        fOut.write(cpuFlags);

        // stav stroje a prepinani pameti
        fOut.write(port80 & 0xff);
        fOut.write(mem.isBootstrap() ? 1 : 0);
        fOut.write(mem.getAmosBank() < 0 ? 0xff : mem.getAmosBank());
        fOut.write(mem.isDisc2Mounted() ? 1 : 0);
        int tapeFlags = 0;
        if (khz1)      { tapeFlags |= 1; }
        if (tapein)    { tapeFlags |= 2; }
        if (tapeo)     { tapeFlags |= 4; }
        if (tapeout)   { tapeFlags |= 8; }
        if (tapestart) { tapeFlags |= 16; }
        if (tapeinv)   { tapeFlags |= 32; }
        fOut.write(tapeFlags);
        fOut.write(0);                          // rezerva

        // 8255 (CWR, PC, PB, PA, preruseni)
        int[] pioState = pio.getState();
        for (int i = 0; i < 5; i++) {
            fOut.write(pioState[i] & 0xff);
        }

        // 8259
        PicState ps = ic.getPicSate();
        fOut.write(ps.icw1 & 0xff);
        fOut.write(ps.icw2 & 0xff);
        fOut.write(ps.icw3 & 0xff);
        fOut.write(ps.icw4 & 0xff);
        fOut.write(ps.ocw1 & 0xff);
        fOut.write(ps.ocw2 & 0xff);
        fOut.write(ps.ocw3 & 0xff);
        fOut.write(ps.irr & 0xff);
        fOut.write(ps.isr & 0xff);
        fOut.write(ps.state.ordinal());
        fOut.write(ps.intack.ordinal());

        // Grafik
        if (cfg.grafik) {
            fOut.write(1);
            fOut.write(graf.D0 & 0xff);
            fOut.write(graf.D1 & 0xff);
            fOut.write(graf.D2 & 0xff);
            int gFlags = 0;
            if (graf.Enabled)   { gFlags |= 1; }
            if (graf.ShowGR)    { gFlags |= 2; }
            if (graf.BitAcces)  { gFlags |= 4; }
            if (graf.PenOn)     { gFlags |= 8; }
            fOut.write(gFlags);
            graf.saveSnapshot(fOut);
        } else {
            fOut.write(0);
        }

        // pamet
        mem.saveSnapshotRam(fOut);
        mem.saveSnapshotVRam(fOut);
    }

    /** Nacte snapshot z proudu. Pri chybne signature, verzi nebo neshode konfigurace vrati
     *  false a stroj se nezmeni (duvod v getLastSnapshotError()). */
    private boolean readSnapshot(BufferedInputStream fIn) throws IOException {
        // signatura se na rozdil od .osn skutecne kontroluje
        if (read8(fIn) != 'I' || read8(fIn) != 'S' || read8(fIn) != 'N') {
            strLastSnapshotError = "Toto není snapshot IQ 151 (chybí signatura ISN).";
            return false;
        }
        int version = read8(fIn);
        if (version != ISN_VERSION) {
            strLastSnapshotError = "Nepodporovaná verze snapshotu: " + version
                    + " (tato verze emulátoru umí " + ISN_VERSION + ").";
            return false;
        }

        byte[] fileCfg = new byte[10];
        for (int i = 0; i < fileCfg.length; i++) {
            fileCfg[i] = (byte) read8(fIn);
        }
        String rozdily = checkSnapshotConfig(fileCfg);
        if (rozdily != null) {
            strLastSnapshotError = "Snapshot byl uložen s jinou konfigurací modulů.\n"
                    + "Nastavte v Tools → Settings:\n" + rozdily;
            return false;
        }

        // od tohoto mista uz se stroj meni
        cfg.V64ena32 = fileCfg[9] != 0;
        mem.Reset(false);       // prebuduje tabulky stranek, RAM nemaze

        // CPU
        int a = read8(fIn);
        int f = read8(fIn);
        cpu.setRegAF((a << 8) | f);
        cpu.setRegB(read8(fIn));
        cpu.setRegC(read8(fIn));
        cpu.setRegD(read8(fIn));
        cpu.setRegE(read8(fIn));
        cpu.setRegH(read8(fIn));
        cpu.setRegL(read8(fIn));
        cpu.setRegSP(read16(fIn));
        cpu.setRegPC(read16(fIn));
        cpu.setMemPtr(read16(fIn));
        cpu.setRegSim(read8(fIn));
        int cpuFlags = read8(fIn);
        cpu.setPendingEI((cpuFlags & 1) != 0);
        cpu.setActiveInt((cpuFlags & 2) != 0);
        cpu.setHalted((cpuFlags & 4) != 0);

        // stav stroje a prepinani pameti
        port80 = read8(fIn);
        boolean bootstrap = read8(fIn) != 0;
        int amosBank = read8(fIn);
        boolean disc2Mounted = read8(fIn) != 0;
        int tapeFlags = read8(fIn);
        khz1      = (tapeFlags & 1) != 0;
        tapein    = (tapeFlags & 2) != 0;
        tapeo     = (tapeFlags & 4) != 0;
        tapeout   = (tapeFlags & 8) != 0;
        tapestart = (tapeFlags & 16) != 0;
        tapeinv   = (tapeFlags & 32) != 0;
        read8(fIn);                             // rezerva

        // 8255
        int[] pioState = new int[5];
        for (int i = 0; i < 5; i++) {
            pioState[i] = read8(fIn);
        }
        pio.setState(pioState);

        // 8259
        PicState ps = new PicState();
        ps.icw1 = read8(fIn);
        ps.icw2 = read8(fIn);
        ps.icw3 = read8(fIn);
        ps.icw4 = read8(fIn);
        ps.ocw1 = read8(fIn);
        ps.ocw2 = read8(fIn);
        ps.ocw3 = read8(fIn);
        ps.irr  = read8(fIn);
        ps.isr  = read8(fIn);
        ps.state  = Pic.init.values()[read8(fIn) % Pic.init.values().length];
        ps.intack = Pic.iack.values()[read8(fIn) % Pic.iack.values().length];
        ic.setPicSate(ps);

        // prepnuti pameti az po mem.Reset()
        mem.setBootstrap(bootstrap);
        if (amosBank != 0xff) {
            mem.SwitchAmos(amosBank);
        }
        if (disc2Mounted) {
            mem.mountDisc2();
            if (floppyCtrl != null) {
                floppyCtrl.dis2mnt = true;
            }
        }

        // Grafik
        if (read8(fIn) != 0) {
            graf.D0 = read8(fIn);
            graf.D1 = read8(fIn);
            graf.D2 = read8(fIn);
            int gFlags = read8(fIn);
            graf.Enabled  = (gFlags & 1) != 0;
            graf.ShowGR   = (gFlags & 2) != 0;
            graf.BitAcces = (gFlags & 4) != 0;
            graf.PenOn    = (gFlags & 8) != 0;
            graf.loadSnapshot(fIn);
        }

        // pamet
        mem.loadSnapshotRam(fIn);
        mem.loadSnapshotVRam(fIn);

        key.Reset();            // aby po nacteni neuvizla klavesa
        redrawScreen();
        return true;
    }

    /** Snapshot do pole bajtu (pro vlozeni do zaznamu a pro kontrolni soucty). */
    public byte[] saveSnapshotToArray() {
        strLastSnapshotError = "";
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(70000);
            BufferedOutputStream fOut = new BufferedOutputStream(bo);
            writeSnapshot(fOut);
            fOut.flush();
            return bo.toByteArray();
        } catch (IOException ex) {
            strLastSnapshotError = "Snapshot se nepodařilo vytvořit: " + ex.getMessage();
            return null;
        }
    }

    public boolean loadSnapshotFromArray(byte[] data) {
        strLastSnapshotError = "";
        try {
            return readSnapshot(new BufferedInputStream(new ByteArrayInputStream(data)));
        } catch (IOException ex) {
            strLastSnapshotError = "Snapshot se nepodařilo načíst: " + ex.getMessage();
            return false;
        }
    }

    /** CRC32 stavu stroje tak, jak ho uklada snapshot. Zaklad kontrolnich souctu
     *  zaznamu a testu determinismu. */
    public long snapshotChecksum() {
        byte[] data = saveSnapshotToArray();
        CRC32 crc = new CRC32();
        if (data != null) {
            crc.update(data, 0, data.length);
        }
        return crc.getValue();
    }

    // ========================================================================
    //  Zaznam cinnosti (.iqr) - viz Recording. Zaznamenava se pocet instrukci mezi
    //  udalostmi (INT 6, INT 5), hodnoty vracene instrukcemi IN a pri zasahu mimo
    //  CPU (nacteni snapshotu, uprava v debuggeru, Reset...) novy snapshot.
    // ========================================================================

    private volatile Recording.Writer rec = null;
    private String strLastRecordingError = "";

    public boolean isRecording() {
        return rec != null;
    }

    public String getLastRecordingError() {
        return strLastRecordingError;
    }

    /** OutputStream pocitajici CRC32 (Java 8 nema OutputStream.nullOutputStream). */
    private static final class CrcOut extends OutputStream {
        final CRC32 crc = new CRC32();

        @Override
        public void write(int b) {
            crc.update(b);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            crc.update(b, off, len);
        }
    }

    /** CRC32 stavu, ktery ovlivnuje beh programu: registry, priznaky CPU, banky pameti, RAM,
     *  VRAM a pamet modulu Grafik. Na rozdil od snapshotu neobsahuje periferie (8255, 8259,
     *  pasku), jejichz stav se pri prehravani udrzuje jen zaznamenanymi hodnotami IN. */
    public long stateChecksum() {
        CrcOut c = new CrcOut();
        try {
            int af = cpu.getRegAF();
            c.write((af >>> 8) & 0xff);
            c.write(af & 0xff);
            c.write(cpu.getRegB());
            c.write(cpu.getRegC());
            c.write(cpu.getRegD());
            c.write(cpu.getRegE());
            c.write(cpu.getRegH());
            c.write(cpu.getRegL());
            c.write(cpu.getRegSP() & 0xff);
            c.write((cpu.getRegSP() >>> 8) & 0xff);
            c.write(cpu.getRegPC() & 0xff);
            c.write((cpu.getRegPC() >>> 8) & 0xff);
            c.write((cpu.isPendingEI() ? 1 : 0) | (cpu.isActiveInt() ? 2 : 0) | (cpu.isHalted() ? 4 : 0));
            c.write(cpu.getRegSim());
            c.write(mem.isBootstrap() ? 1 : 0);
            c.write(mem.getAmosBank() & 0xff);
            c.write(mem.isDisc2Mounted() ? 1 : 0);
            mem.saveSnapshotRam(c);
            mem.saveSnapshotVRam(c);
            if (cfg.grafik) {
                graf.saveSnapshot(c);
            }
        } catch (IOException ex) {
            // CrcOut nevyhazuje vyjimky
        }
        return c.crc.getValue();
    }

    private Recording.Environment recordingEnvironment() {
        Recording.Environment env = new Recording.Environment();
        env.config = snapshotConfigBlock();
        env.amosAutorun = utils.Config.amosautorun;
        env.felAutorun = utils.Config.felautorun;
        env.sdromAutorun = utils.Config.sdromautorun;
        env.romCrc = mem.romChecksum();
        return env;
    }

    /** Zacne zaznam do souboru. Volat s pozastavenou nebo bezici emulaci; stav se vyfoti snapshotem. */
    public boolean startRecording(String filename) {
        strLastRecordingError = "";
        if (rec != null) {
            strLastRecordingError = "Záznam už běží.";
            return false;
        }
        boolean pau = paused;
        stopEmulation();
        boolean ok = false;
        Recording.Writer w = null;
        try {
            w = new Recording.Writer(filename, "jIQ151", recordingEnvironment());
            byte[] snap = saveSnapshotToArray();
            if (snap == null) {
                throw new IOException(strLastSnapshotError);
            }
            w.writeSnapshot(snap);
            w.begin(cpu.instrCount);
            w.pauseChecksum = stateChecksum();
            rec = w;
            updateTitle();
            recInt6 = 0;
            pendingRewindPoint = false;
            rewindPoints.clear();
            addRewindPoint(snap);
            ok = rec != null;
        } catch (IOException ex) {
            strLastRecordingError = "Záznam se nepodařilo zahájit: " + ex.getMessage();
            if (w != null) {
                w.abort();
            }
        }
        if (!pau) {
            startEmulation();
        }
        return ok;
    }

    /** Ukonci zaznam a zavre soubor. */
    public boolean stopRecording() {
        Recording.Writer w = rec;
        if (w == null) {
            return true;
        }
        strLastRecordingError = "";
        boolean pau = paused;
        stopEmulation();
        boolean ok = false;
        try {
            checkRecordingSplit();              // zasah, ke kteremu doslo behem pauzy
            w = rec;
            if (w != null) {
                w.endFrame(cpu.instrCount, Recording.TERM_END);
                w.flushBlock(stateChecksum());
                w.finish();
                ok = true;
            }
        } catch (IOException ex) {
            strLastRecordingError = "Záznam se nepodařilo dokončit: " + ex.getMessage();
            if (w != null) {
                w.abort();
            }
        }
        rec = null;
        updateTitle();
        rewindPoints.clear();
        if (!pau) {
            startEmulation();
        }
        return ok;
    }

    /** Volano emulacnim vlaknem na hranici instrukce tesne pred udalosti, ktera ukoncuje frame. */
    private void recordFrameEnd(int term) {
        Recording.Writer w = rec;
        if (w == null) {
            return;
        }
        if (term == Recording.TERM_INT6) {
            recInt6++;
        }
        try {
            if (w.endFrame(cpu.instrCount, term)) {
                w.flushBlock(stateChecksum());
                // snapshot se vezme az po vyvolani preruseni (viz addPendingRewindPoint)
                pendingRewindPoint = term == Recording.TERM_INT6 || term == Recording.TERM_INT5;
            }
        } catch (IOException ex) {
            recordingFailed(ex);
        }
    }

    /** Pri obnoveni emulace porovna stav se stavem pri zastaveni. Rozdil znamena zasah mimo CPU
     *  (debugger, nacteni snapshotu, Reset...), ktery se do framu zapsat neda, proto se
     *  zaznam rozdeli a vlozi se novy snapshot. */
    private void checkRecordingSplit() {
        Recording.Writer w = rec;
        if (w == null) {
            return;
        }
        try {
            if (stateChecksum() != w.pauseChecksum) {
                w.endFrame(cpu.instrCount, Recording.TERM_SPLIT);
                w.flushBlock(w.pauseChecksum);
                byte[] snap = saveSnapshotToArray();
                if (snap == null) {
                    throw new IOException(strLastSnapshotError);
                }
                w.writeSnapshot(snap);
                w.begin(cpu.instrCount);
                w.pauseChecksum = stateChecksum();
                pendingRewindPoint = false;
                addRewindPoint(snap);
            }
        } catch (IOException ex) {
            recordingFailed(ex);
        }
    }

    // ------------------------------------------------- rewind behem zaznamu

    /** Bod, do ktereho se lze behem zaznamu vratit: snapshot na hranici bloku framu a delka
     *  souboru v tu chvili. Snapshot je komprimovany. */
    private static final class RewindPoint {
        byte[] packed;
        long offset;
        long frames;
        long int6;              // pocet INT 6 od zacatku zaznamu = emulovany cas v 1/50 s
    }

    /** Jak daleko do minulosti se lze vratit (INT 6 = 50 Hz): 5 minut. */
    private static final long REWIND_HISTORY_INT6 = 5 * 60 * 50;

    private final java.util.ArrayDeque<RewindPoint> rewindPoints = new java.util.ArrayDeque<RewindPoint>();
    private long recInt6;
    private boolean pendingRewindPoint;

    /** Zalozi bod po vyvolani preruseni, ktere ukoncilo blok framu. Stav je pak presne takovy,
     *  jaky bude pri prehravani za poslednim framem bloku. */
    private void addPendingRewindPoint() {
        if (pendingRewindPoint) {
            pendingRewindPoint = false;
            addRewindPoint(null);
        }
    }

    private void addRewindPoint(byte[] snap) {
        Recording.Writer w = rec;
        if (w == null) {
            return;
        }
        try {
            if (snap == null) {
                snap = saveSnapshotToArray();
                if (snap == null) {
                    throw new IOException(strLastSnapshotError);
                }
            }
            RewindPoint p = new RewindPoint();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(16384);
            java.util.zip.DeflaterOutputStream dos = new java.util.zip.DeflaterOutputStream(bo,
                    new java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED));
            dos.write(snap);
            dos.close();
            p.packed = bo.toByteArray();
            p.offset = w.position();
            p.frames = w.getTotalFrames();
            p.int6 = recInt6;
            rewindPoints.addLast(p);
            while (!rewindPoints.isEmpty() && p.int6 - rewindPoints.peekFirst().int6 > REWIND_HISTORY_INT6) {
                rewindPoints.removeFirst();
            }
        } catch (IOException ex) {
            recordingFailed(ex);
        }
    }

    /** Doba (v sekundach emulovaneho casu), o kterou se lze nejvyse vratit. */
    public int getRewindAvailableSeconds() {
        RewindPoint first = rewindPoints.peekFirst();
        return first == null ? 0 : (int) ((recInt6 - first.int6) / 50);
    }

    /** Vrati stroj i zaznam o zadany pocet sekund (s presnosti asi na sekundu, nejdal na zacatek
     *  historie), zahodi zaznamenanou cast a nechá emulaci pozastavenou. Zaznam pokracuje od
     *  tohoto mista. */
    public boolean rewindRecording(int seconds) {
        strLastRecordingError = "";
        Recording.Writer w = rec;
        if (w == null) {
            strLastRecordingError = "Záznam neběží.";
            return false;
        }
        stopEmulation();
        w = rec;
        if (w == null) {
            return false;
        }
        long target = recInt6 - (long) seconds * 50;
        RewindPoint pick = rewindPoints.peekFirst();
        for (RewindPoint p : rewindPoints) {
            if (p.int6 <= target) {
                pick = p;
            }
        }
        if (pick == null) {
            strLastRecordingError = "Není kam se vrátit.";
            return false;
        }
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(70000);
            java.util.zip.InflaterInputStream iis = new java.util.zip.InflaterInputStream(
                    new ByteArrayInputStream(pick.packed));
            byte[] buf = new byte[8192];
            int n;
            while ((n = iis.read(buf)) > 0) {
                bo.write(buf, 0, n);
            }
            while (rewindPoints.peekLast() != pick) {
                rewindPoints.removeLast();
            }
            w.rewindTo(pick.offset, pick.frames);
            if (!loadSnapshotFromArray(bo.toByteArray())) {
                throw new IOException(strLastSnapshotError);
            }
            w.begin(cpu.instrCount);
            w.pauseChecksum = stateChecksum();
            recInt6 = pick.int6;
            pendingRewindPoint = false;
            breakRequested.set(false);
        } catch (IOException ex) {
            recordingFailed(ex);
            return false;
        }
        return true;
    }

    private void recordingFailed(IOException ex) {
        strLastRecordingError = "Záznam byl přerušen: " + ex.getMessage();
        System.err.println(strLastRecordingError);
        Recording.Writer w = rec;
        rec = null;
        updateTitle();
        if (w != null) {
            w.abort();
        }
    }

    // ------------------------------------------------------------ prehravani zaznamu

    /** Stav prehravani. Prehravani vraci zaznamenane hodnoty IN a vyvolava zaznamenana
     *  preruseni na stejne instrukci jako pri zaznamu; periferie (SD-ROM, disketa) se nevolaji. */
    private static final class Replay {
        Recording.Data data;
        int item = -1;
        java.util.List<Recording.Frame> frames;
        int fi;
        Recording.Frame cur;
        long checkpoint;
        long instrLeft;
        int inPos;
        long frameNo;
        long tAcc;
        boolean finished;
        String error;
        long pauseChecksum;
        boolean savedAmos, savedFel, savedSdrom;
    }

    private volatile Replay play;
    private String strLastPlaybackError = "";
    private String strLastPlaybackResult = "";

    public boolean isPlaying() {
        return play != null;
    }

    public String getLastPlaybackError() {
        return strLastPlaybackError;
    }

    /** Zprava o konci posledniho prehravani (uspech i chyba). */
    public String getLastPlaybackResult() {
        return strLastPlaybackResult;
    }

    /** Spusti prehravani zaznamu .iqr od jeho prvniho snapshotu. */
    public boolean startPlayback(String filename) {
        strLastPlaybackError = "";
        if (rec != null) {
            strLastPlaybackError = "Nejdřív ukončete záznam.";
            return false;
        }
        if (play != null) {
            stopPlayback();
        }
        Recording.Data d;
        try {
            d = Recording.read(filename);
        } catch (IOException ex) {
            strLastPlaybackError = "Záznam nelze načíst: " + ex.getMessage();
            return false;
        }
        if (d.items.isEmpty() || d.items.get(0).snapshot == null) {
            strLastPlaybackError = "Záznam neobsahuje počáteční snapshot.";
            return false;
        }
        if (d.env.romCrc != mem.romChecksum()) {
            strLastPlaybackError = "Záznam byl pořízen s jinou sadou ROM, přehrání by se rozešlo.";
            return false;
        }
        stopEmulation();
        Replay r = new Replay();
        r.data = d;
        r.savedAmos = utils.Config.amosautorun;
        r.savedFel = utils.Config.felautorun;
        r.savedSdrom = utils.Config.sdromautorun;
        utils.Config.amosautorun = d.env.amosAutorun;
        utils.Config.felautorun = d.env.felAutorun;
        utils.Config.sdromautorun = d.env.sdromAutorun;
        if (!replayNextFrame(r) || r.error != null) {
            strLastPlaybackError = r.error != null ? r.error : "Záznam neobsahuje žádné framy.";
            restoreAutorun(r);
            startEmulation();
            return false;
        }
        r.pauseChecksum = stateChecksum();
        breakRequested.set(false);
        play = r;
        updateTitle();
        startEmulation();
        return true;
    }

    /** Ukonci prehravani na pokyn uzivatele; stroj zustane v aktualnim stavu (pozastaveny). */
    public void stopPlayback() {
        if (play == null) {
            return;
        }
        stopEmulation();
        finishPlayback("Přehrávání ukončeno uživatelem.", false, true);
    }

    private void restoreAutorun(Replay r) {
        utils.Config.amosautorun = r.savedAmos;
        utils.Config.felautorun = r.savedFel;
        utils.Config.sdromautorun = r.savedSdrom;
    }

    /** @param notify ukaze zpravu v dialogu
     *  @param normalSpeed po konci prehravani vrati rychlost emulace na 1x (stroj je pozastaveny) */
    private void finishPlayback(String msg, boolean notify, boolean normalSpeed) {
        Replay r = play;
        if (r == null) {
            return;
        }
        play = null;
        updateTitle();
        cpu.instrLimit = Long.MAX_VALUE;
        restoreAutorun(r);
        strLastPlaybackResult = msg;
        if (normalSpeed) {
            if (frame != null) {
                javax.swing.SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        frame.setNormalSpeed();     // nastavi i polozku v menu
                    }
                });
            } else {
                nSpeed = 2;
            }
        }
        if (r.error != null) {
            strLastPlaybackError = msg;
        }
        if (notify) {
            final String text = msg;
            if (frame != null) {
                javax.swing.SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        javax.swing.JOptionPane.showMessageDialog(frame, text, "Přehrávání",
                                javax.swing.JOptionPane.INFORMATION_MESSAGE);
                    }
                });
            } else {
                System.err.println(text);
            }
        }
    }

    /** Pripravi dalsi frame; po SPLIT nacte novy snapshot. false = konec dat nebo chyba. */
    private boolean replayNextFrame(Replay r) {
        while (r.frames == null || r.fi >= r.frames.size()) {
            r.item++;
            if (r.item >= r.data.items.size()) {
                r.finished = true;
                return false;
            }
            Recording.Item it = r.data.items.get(r.item);
            if (it.snapshot != null) {
                if (!loadSnapshotFromArray(it.snapshot)) {
                    r.error = "Snapshot v záznamu nelze načíst: " + strLastSnapshotError;
                    return false;
                }
                r.frames = null;
            } else {
                r.frames = it.frames;
                r.fi = 0;
                r.checkpoint = it.checkpoint;
            }
        }
        r.cur = r.frames.get(r.fi++);
        r.instrLeft = r.cur.instr;
        r.inPos = 0;
        return true;
    }

    /** Hodnota instrukce IN pri prehravani: zaznamenana, port se musi shodovat. */
    private int replayIn(Replay r, int port) {
        clk.addTstates(4);
        port &= 0xff;
        Recording.Frame f = r.cur;
        if (f == null || r.inPos >= f.ports.length || f.ports[r.inPos] != port) {
            r.error = String.format("Rozjezd ve framu %d: instrukce IN z portu %02X, v záznamu %s.",
                    r.frameNo, port,
                    (f == null || r.inPos >= f.ports.length) ? "žádný další IN"
                            : String.format("IN z portu %02X", f.ports[r.inPos]));
            cpu.instrLimit = 0;                 // dokonci instrukci a vrat se z execute()
            return 0xff;
        }
        return f.values[r.inPos++];
    }

    /** Konec framu: kontrola poctu IN a kontrolniho souctu, pak udalost, ktera frame ukoncila. */
    private void replayFrameEnd(Replay r) {
        Recording.Frame f = r.cur;
        if (r.inPos != f.ports.length) {
            r.error = String.format("Rozjezd ve framu %d: provedeno %d instrukcí IN, v záznamu %d.",
                    r.frameNo, r.inPos, f.ports.length);
            return;
        }
        if (r.fi >= r.frames.size() && stateChecksum() != r.checkpoint) {
            r.error = String.format("Rozjezd: stav stroje se v okolí framu %d liší od záznamu (kontrolní součet).",
                    r.frameNo);
            return;
        }
        r.frameNo++;
        switch (f.term) {
            case Recording.TERM_INT6:
                ic.assertInt(6);
                break;
            case Recording.TERM_INT5:
                ic.assertInt(5);
                break;
            case Recording.TERM_END:
                r.finished = true;
                return;
            default:
                break;                          // SPLIT: dalsi polozkou je novy snapshot
        }
        replayNextFrame(r);
    }

    /** Jeden tik (20 ms) prehravani: stejny pocet T-stavu jako normalni tik, ale s hranicemi framu. */
    private void replayTick() {
        Replay r = play;
        final long budget = (long) nSpeed * 20 * 1024;
        long used = 0;
        while (r.error == null && !r.finished && used < budget && !paused) {
            while (r.instrLeft == 0 && r.error == null && !r.finished) {
                replayFrameEnd(r);
            }
            if (r.error != null || r.finished) {
                break;
            }
            long before = clk.getTstates();
            long c0 = cpu.instrCount;
            cpu.instrLimit = c0 + r.instrLeft;
            cpu.execute(before + Math.min(1024, budget - used));
            cpu.instrLimit = Long.MAX_VALUE;
            long di = cpu.instrCount - c0;
            long dt = clk.getTstates() - before;
            r.instrLeft -= di;
            used += dt;
            r.tAcc += dt;
            while (r.tAcc >= 1024) {
                r.tAcc -= 1024;
                khz1 = !khz1;
                if (khz1) {
                    tapeout = tapeo;
                }
            }
            if (di == 0 && dt == 0) {
                break;
            }
        }
        if (r.error != null || r.finished) {
            String msg = r.error != null ? "Přehrávání zastaveno: " + r.error
                    : "Přehrávání dokončeno (" + r.frameNo + " framů"
                    + (r.data.complete ? "" : ", záznam je neúplný") + ").";
            finishPlayback(msg, true, true);
            stopEmulation();                    // pauza na konci; volano z emulacniho vlakna
        }
    }

    /** Ulozi kompletni stav stroje do souboru .isn.
     *  @return true pri uspechu, jinak viz getLastSnapshotError() */
    public boolean saveSnapshot(String filename) {
        strLastSnapshotError = "";
        BufferedOutputStream fOut = null;
        try {
            fOut = new BufferedOutputStream(new FileOutputStream(filename));

            writeSnapshot(fOut);

            fOut.close();
            fOut = null;
            return true;
        } catch (IOException ex) {
            strLastSnapshotError = "Snapshot se nepodařilo uložit: " + ex.getMessage();
            Logger.getLogger(Iq.class.getName()).log(Level.SEVERE, null, ex);
            return false;
        } finally {
            if (fOut != null) {
                try { fOut.close(); } catch (IOException ex) { }
            }
        }
    }

    /** Nacte stav stroje ze souboru .isn. Pri chybne signature nebo neshode
     *  konfigurace modulu se stroj vubec nezmeni.
     *  @return true pri uspechu, jinak viz getLastSnapshotError() */
    public boolean loadSnapshot(String filename) {
        strLastSnapshotError = "";
        BufferedInputStream fIn = null;
        try {
            fIn = new BufferedInputStream(new FileInputStream(filename));

            boolean ok = readSnapshot(fIn);
            fIn.close();
            fIn = null;
            return ok;
        } catch (IOException ex) {
            if (strLastSnapshotError.isEmpty()) {
                strLastSnapshotError = "Snapshot se nepodařilo načíst: " + ex.getMessage();
            }
            Logger.getLogger(Iq.class.getName()).log(Level.SEVERE, null, ex);
            return false;
        } finally {
            if (fIn != null) {
                try { fIn.close(); } catch (IOException ex) { }
            }
        }
    }
}
