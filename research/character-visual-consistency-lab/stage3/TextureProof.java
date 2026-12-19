package lab;

/** Static texture registration. RGBA bytes, native 512 artwork. No frame clock. */
public final class TextureProof {
 public static final int N=512, BYTES=N*N*4;
 public record Box(int x,int y,int width,int height){}
 public record Registration(Box mouth,double shiftX,double shiftY,boolean mouthOnly){}
 public record Point(double x,double y){}
 static double area(Point p,Point q,Point r){
  return (q.x-p.x)*(r.y-p.y)-(q.y-p.y)*(r.x-p.x);
 }
 static int pix(int x,int y){return (y*N+x)*4;}
 static void sample(byte[] src,double x,double y,byte[] dst,int j,double weight){
  int u=(int)x,v=(int)y,i=pix(u,v);
  double f=x-u,g=y-v;
  for(int c=0;c<3;c++,i++){
   double a=(src[i]&255)*(1-f)+(src[i+4]&255)*f;
   double b=(src[i+N*4]&255)*(1-f)+(src[i+N*4+4]&255)*f;
   dst[j+c]=(byte)Math.round((dst[j+c]&255)*(1-weight)+weight*(a*(1-g)+b*g));
  }
 }
 // Rasterise a regular destination grid with two inverse affine maps in every cell.
 static void mesh(byte[] src,byte[] dst,int[] xs,int[] ys,Point[][] uv,boolean feather){
  for(int r=0;r<ys.length-1;r++)for(int c=0;c<xs.length-1;c++){
   Point a=uv[r][c],b=uv[r][c+1],d=uv[r+1][c],e=uv[r+1][c+1];
   if(area(a,b,e)<=0||area(a,e,d)<=0)throw new IllegalArgumentException("fold");
   for(int y=ys[r];y<ys[r+1];y++)for(int x=xs[c];x<xs[c+1];x++){
    double f=(x-xs[c])/(double)(xs[c+1]-xs[c]),g=(y-ys[r])/(double)(ys[r+1]-ys[r]);
    double lo=Math.min(f,g),hi=Math.max(f,g);
    Point mid=f>=g?b:d;
    double u=(1-hi)*a.x+(hi-lo)*mid.x+lo*e.x;
    double v=(1-hi)*a.y+(hi-lo)*mid.y+lo*e.y;
    double w=1;
    if(feather){
     int edge=Math.min(Math.min(x-xs[0],xs[xs.length-1]-x),Math.min(y-ys[0],ys[ys.length-1]-y));
     w=Math.min(1,edge/2.);
    }
    sample(src,u,v,dst,pix(x,y),w);
   }
  }
 }
 public static void proof(byte[] base,byte[] original,Registration reg,byte[] result){
  if(base.length!=BYTES||original.length!=BYTES||result.length!=BYTES||result==base||result==original)throw new IllegalArgumentException();
  System.arraycopy(base,0,result,0,BYTES);
  if(reg==null)return;
  Box m=reg.mouth;
  if(m.x<279||m.x+m.width>350||m.y<228||m.y+m.height>270||m.width<4||m.height<4||
     !Double.isFinite(reg.shiftX)||!Double.isFinite(reg.shiftY)||Math.abs(reg.shiftX)>5||Math.abs(reg.shiftY)>5)
    throw new IllegalArgumentException("registration");
  int[] xs={226,244,275,310,344,373,390},ys={153,176,202,224,240,248};
  Point[][] uv=new Point[ys.length][xs.length];
  for(int j=0;j<ys.length;j++)for(int i=0;i<xs.length;i++){
   double w=(i==0||i==xs.length-1||j==0||j==ys.length-1)?0:(i==1||i==5?.25:1);
   uv[j][i]=new Point(xs[i]+w*reg.shiftX,ys[j]+w*reg.shiftY);
  }
  if(!reg.mouthOnly)mesh(original,result,xs,ys,uv,true);
  // Neutral lower face. Keep the existing jaw. Clear old ink only in the lip bed.
  for(int y=222;y<266;y++)for(int x=226;x<390;x++){
   int j=pix(x,y);
   // Keep the seam away from the eyes and from the line under the chin.
   double side=Math.min(1,Math.max(0,(Math.abs(x-310)-42)/12.));
   double fade=Math.max(0,Math.min(1,(y-242+side*10)/6.));
   if(fade>0)sample(base,x,y,result,j,fade);
   if(!reg.mouthOnly&&y>=m.y-1&&y<=248&&x>=m.x-1&&x<=m.x+m.width+1)
    System.arraycopy(base,pix(303+(x-279)%9,243+(y-227)%5),result,j,4);
   if(y>=249&&y<261&&x>=301&&x<327)
    System.arraycopy(base,pix(303+(x-301)%9,243+(y-249)%5),result,j,4);
  }
  int h=Math.min(23,m.height),w=m.width;
  int x0=314-w/2,y0=254-h/2;
  int[] mx={x0,314,x0+w},my={y0,254,y0+h};
  Point[][] mm=new Point[3][3];
  for(int r=0;r<3;r++)for(int c=0;c<3;c++)
   mm[r][c]=new Point(m.x+mx[c]-x0,m.y+(my[r]-y0)*(double)m.height/h);
  mesh(original,result,mx,my,mm,true);
 }
}
