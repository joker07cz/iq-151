package gui;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.awt.event.MouseMotionListener;
import java.awt.geom.AffineTransform;
import java.awt.image.AffineTransformOp;
import java.awt.image.BufferedImage;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import machine.Iq;

/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */

/**
 *
 * @author admin
 */
public class JIQScreen extends javax.swing.JPanel implements MouseMotionListener, MouseListener {

    private BufferedImage image;

    // Pomer bodu 6:5: obraz 560 px siroky se vodorovne roztahne na 672 px (x1,2).
    // Kazdy vystupni sloupec je vazeny prumer zdrojovych sloupcu, ktere pokryva
    // (6 vystupnich = 5 zdrojovych), takze pixely nemaji nerovnomernou sirku.
    private static final int SRC_W = 560;
    private static final int OUT_W = SRC_W * 6 / 5; // 672
    private boolean aspect65 = false;

    // Scanlines jako ve webulatoru: spodni polovina kazdeho obrazoveho radku
    // (zde 2 px vysoky, tedy spodni 1 px) se ztmavi pruhlednou cernou.
    private static final Color SCAN_COLOR = new Color(0, 0, 0, 166); // alfa 0,65
    private boolean scanlines = false;
    private BufferedImage scaled;
    private int[] srcRow = new int[SRC_W];
    private int[] outRow = new int[OUT_W];
    private final int[] wIdx = new int[OUT_W]; // index prvniho zdrojoveho sloupce
    private final int[] wFirst = new int[OUT_W]; // vaha prvniho (z 5), zbytek ma druhy
    
    private AffineTransform tr;
    private AffineTransformOp trOp;
    private RenderingHints rHints;
    private Iq m;
    Rectangle selection;
    Rectangle lastselection=null;
    Point anchor;
    
    /**
     * Creates new form JIQScreen
     */
    public JIQScreen() {
        initComponents();
        addMouseListener(this);
        addMouseMotionListener(this);
            
        image = null;
        
        tr = AffineTransform.getScaleInstance(1.0f, 2.0f);
        
        rHints = new RenderingHints(RenderingHints.KEY_INTERPOLATION,
            RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        rHints.put(RenderingHints.KEY_RENDERING,
            RenderingHints.VALUE_RENDER_SPEED);
        rHints.put(RenderingHints.KEY_ANTIALIASING,
            RenderingHints.VALUE_ANTIALIAS_OFF);
        rHints.put(RenderingHints.KEY_COLOR_RENDERING,
            RenderingHints.VALUE_COLOR_RENDER_SPEED);
        
        trOp = new AffineTransformOp(tr, rHints);
        
        for (int x = 0; x < OUT_W; x++) {
            int s0 = (5 * x) / 6;
            wIdx[x] = s0;
            wFirst[x] = Math.min(5 * x + 5, 6 * (s0 + 1)) - 5 * x;
        }

        setPanelSize();

    } // constructor

    private void setPanelSize() {
        Dimension d = new Dimension(aspect65 ? OUT_W : SRC_W, 544);
        setMinimumSize(d);
        setMaximumSize(d);
        setPreferredSize(d);
    }

    public void setScanlines(boolean b) {
        scanlines = b;
        repaint();
    }

    public void setAspect65(boolean b) {
        aspect65 = b;
        setPanelSize();
        revalidate();
        repaint();
    }

    /** Prevod souradnice mysi (X) na souradnici zdrojoveho obrazu. */
    private int toSrcX(int x) {
        return aspect65 ? (x * 5) / 6 : x;
    }

    private void paintAspect(Graphics2D gc2) {
        if (scaled == null) {
            scaled = new BufferedImage(OUT_W, 544, BufferedImage.TYPE_INT_RGB);
        }
        int h = Math.min(image.getHeight(), 272);
        for (int y = 0; y < h; y++) {
            image.getRGB(0, y, SRC_W, 1, srcRow, 0, SRC_W);
            for (int x = 0; x < OUT_W; x++) {
                int s0 = wIdx[x];
                int w0 = wFirst[x];
                int p0 = srcRow[s0];
                if (w0 == 5 || s0 + 1 >= SRC_W) {
                    outRow[x] = p0;
                } else {
                    int p1 = srcRow[s0 + 1];
                    int w1 = 5 - w0;
                    int r = (((p0 >> 16) & 0xff) * w0 + ((p1 >> 16) & 0xff) * w1 + 2) / 5;
                    int g = (((p0 >> 8) & 0xff) * w0 + ((p1 >> 8) & 0xff) * w1 + 2) / 5;
                    int b = ((p0 & 0xff) * w0 + (p1 & 0xff) * w1 + 2) / 5;
                    outRow[x] = (r << 16) | (g << 8) | b;
                }
            }
            scaled.setRGB(0, 2 * y, OUT_W, 1, outRow, 0, OUT_W);
            scaled.setRGB(0, 2 * y + 1, OUT_W, 1, outRow, 0, OUT_W);
        }
        gc2.drawImage(scaled, 0, 0, null);
    }

    public void setImage(BufferedImage img) {
        image = img;
    } // setImage
       
    public void setMachine(Iq inM) {
        m=inM;
    }
    
    @Override
    public void paintComponent(Graphics gc) {
        Graphics2D gc2 = (Graphics2D) gc;

        if (image != null) {
            if (aspect65) {
                paintAspect(gc2);
            } else {
                gc2.drawImage(image, trOp, 0, 0);
            }
        }
        if (scanlines && image != null) {
            gc2.setColor(SCAN_COLOR);
            int w = aspect65 ? OUT_W : SRC_W;
            for (int y = 1; y < 544; y += 2) {
                gc2.fillRect(0, y, w, 1);
            }
        }
        if (selection != null) {
            Graphics2D g2d = (Graphics2D) gc;
            g2d.setColor(new Color(0, 0x78, 0xD7));
            g2d.draw(selection);
        }

    } // paintComponent
            
    /**
     * This method is called from within the constructor to initialize the form.
     * WARNING: Do NOT modify this code. The content of this method is always
     * regenerated by the Form Editor.
     */
    @SuppressWarnings("unchecked")
    // <editor-fold defaultstate="collapsed" desc="Generated Code">//GEN-BEGIN:initComponents
    private void initComponents() {

        setDoubleBuffered(false);
        setMaximumSize(new java.awt.Dimension(396, 296));

        javax.swing.GroupLayout layout = new javax.swing.GroupLayout(this);
        this.setLayout(layout);
        layout.setHorizontalGroup(
            layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGap(0, 396, Short.MAX_VALUE)
        );
        layout.setVerticalGroup(
            layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGap(0, 296, Short.MAX_VALUE)
        );
    }// </editor-fold>//GEN-END:initComponents
    public void mousePressed(MouseEvent e) {
        anchor = e.getPoint();
        if(e.getButton()==MouseEvent.BUTTON3){
           JPopupMenu pasteMenu = new JPopupMenu("PasteMenu"); 
           JMenuItem item3 = new JMenuItem("Paste");                
                item3.addActionListener(new ActionListener() {
                    @Override
                    public void actionPerformed(ActionEvent arg0) {
                        PasteFromClip();
                    }
                });
                pasteMenu.add(item3);
                pasteMenu.show(e.getComponent(), e.getX(), e.getY());
        }else{
         selection = new Rectangle(anchor);
        }
    }

    public void mouseDragged(MouseEvent e) {
        if (selection != null) {
            selection.setBounds((int) Math.min(anchor.x, e.getX()), (int) Math.min(anchor.y, e.getY()),
                    (int) Math.abs(e.getX() - anchor.x), (int) Math.abs(e.getY() - anchor.y));
        }
        repaint();
    }

    public void mouseReleased(MouseEvent e) {
        if (selection != null) {
            if (!selection.isEmpty()) {
                lastselection=selection;
                JPopupMenu selectMenu = new JPopupMenu("Selection");
                selectMenu.addPopupMenuListener(new PopupMenuListener() {
                    @Override
                    public void popupMenuCanceled(PopupMenuEvent arg0) {
                        lastselection=null;
                    }
                    @Override
                    public void popupMenuWillBecomeVisible(PopupMenuEvent arg0) {                       
                    }
                    @Override
                    public void popupMenuWillBecomeInvisible(PopupMenuEvent arg0) {                       
                    }
                });
                JMenuItem item1 = new JMenuItem("Copy");                
                item1.addActionListener(new ActionListener() {
                    @Override
                    public void actionPerformed(ActionEvent arg0) {
                        CopyToClip(lastselection);
                        lastselection=null;
                    }
                });
                selectMenu.add(item1);                
                selectMenu.show(e.getComponent(), e.getX(), e.getY());
            }
        }
        selection = null;
        repaint();
    }
    
    public void CopyToClip(Rectangle selection){
        String strClipContent = "";
        byte vm[][] = m.getVideoMemory();
        int nLeftBorderX=20;
        int nTopBorderY=14; 
        int nPg = 1;
        int nCharSize=16;
         if (m.getConfig().getVideo() == m.getConfig().VIDEO64) {
          nCharSize=8; 
          nPg = 2;
         }       
        // vyber je v souradnicich obrazovky, dale se pocita v souradnicich obrazu
        int selLeft = toSrcX(selection.x);
        int selRight = toSrcX(selection.x + selection.width);
        selection = new Rectangle(selLeft, selection.y, selRight - selLeft, selection.height);
        int x1=(selection.x-nLeftBorderX)>0?(selection.x-nLeftBorderX):0;
        int y1=(selection.y-nTopBorderY)>0?(selection.y-nTopBorderY):0;
        int x2=((selection.x+selection.width)-nLeftBorderX)>0?((selection.x+selection.width)-nLeftBorderX):0;        
        int y2=((selection.y+selection.height)-nTopBorderY)>0?((selection.y+selection.height)-nTopBorderY):0;
        int newX1=Math.round((float)x1/(float)nCharSize);
        int newY1=Math.round((float)y1/(float)16);
        int newX2=Math.round((float)x2/(float)nCharSize);
        if(newX2>nPg*32){
            newX2=nPg*32;
        }
        int newY2=Math.round((float)y2/(float)16);
        if(newY2>nPg*32){
            newY2=nPg*32;
        }
        String strLine="";
        int posX=0,posY=0;
        for (int j = 0; j < nPg; j++) {
            for (int i = 0; i < 1024; i++) {
                if (((posX >= newX1) && (posX < newX2)) && ((posY >= newY1) && (posY < newY2))) {                    
                    strLine += (char) ((vm[j][i] & 0x7f) > 32 ? (vm[j][i] & 0x7f) : 32);
                }
                posX++;
                if (((posY >= newY1) && (posY < newY2)) && (posX == newX2)) {                    
                    strLine=strLine.replaceAll("\\s+$", "")+(char)10;
                    strClipContent+=strLine;
                    strLine="";
                }
                if (posX >= nPg * 32) {
                    posX = 0;
                    posY++;
                }
            }
        }
        if(!strClipContent.isEmpty()){
            strClipContent=strClipContent.substring(0, strClipContent.length() - 1);
        }
        Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
        StringSelection strSel = new StringSelection(strClipContent);
        clipboard.setContents(strSel, null);
    }
    
    public void PasteFromClip(){
        Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
        Transferable transf = clipboard.getContents(null);
        if (transf.isDataFlavorSupported(DataFlavor.stringFlavor)) {
            try {
                String strPaste = (String) transf.getTransferData(DataFlavor.stringFlavor);
                if(!strPaste.isEmpty()){
                   m.getKeyboard().StopPasteFromClipboard();
                   m.getKeyboard().StartPasteFromClipboard(strPaste);
                }                
            } catch (Exception ex) {
            }
        }
    }

    // unused
    public void mouseMoved(MouseEvent e) {
    }
    public void mouseClicked(MouseEvent e) {
    }
    public void mouseEntered(MouseEvent e) {
    }
    public void mouseExited(MouseEvent e) {
    }
    // Variables declaration - do not modify//GEN-BEGIN:variables
    // End of variables declaration//GEN-END:variables
}
