import com.cburch.logisim.file.*;
import com.cburch.logisim.circuit.*;
import com.cburch.logisim.comp.*;
import java.awt.*;
import java.awt.image.*;
import javax.imageio.ImageIO;
import java.io.*;
public class Render {
 public static void main(String[] args) throws Exception {
  var file=new Loader(null).openLogisimFile(new File(args[0]));
  var c=file.getCircuit(args[1]);
  var img=new BufferedImage(2900,3200,BufferedImage.TYPE_INT_RGB);
  var g=img.createGraphics();g.setColor(Color.WHITE);g.fillRect(0,0,img.getWidth(),img.getHeight());g.scale(2,2);
  var project=new com.cburch.logisim.proj.Project(file); var state=CircuitState.createRootState(project,c);
  var ctx=new ComponentDrawContext(null,c,state,g,g,true);ctx.setShowState(false);ctx.setShowColor(false);
  c.draw(ctx,null);g.dispose();ImageIO.write(img,"png",new File(args[2]));System.exit(0);
 }
}
