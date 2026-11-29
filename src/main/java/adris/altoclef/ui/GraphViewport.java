package adris.altoclef.ui;

/** Positions are relative to the clipped canvas, in GUI pixels. */
final class GraphViewport {
    double scale = 1, x, y;
    private int width=1, height=1, contentWidth=1, contentHeight=1;
    private boolean autoFit=true;

    void resize(int w,int h,int graphWidth,int graphHeight) {
        width=Math.max(1,w);
        height=Math.max(1,h);
        contentWidth=Math.max(1,graphWidth);
        contentHeight=Math.max(1,graphHeight);
        if(autoFit) fit(); else constrain();
    }
    private double fitScale() {
        return Math.min(1, Math.min((double)width/contentWidth,(double)height/contentHeight));
    }
    void fit() {
        autoFit=true;
        scale=fitScale();
        x=(width-contentWidth*scale)/2;
        y=(height-contentHeight*scale)/2;
    }
    double graphX(double screenX) { return (screenX-x)/scale; }
    double graphY(double screenY) { return (screenY-y)/scale; }
    void zoom(double steps,double anchorX,double anchorY) {
        double next=Math.clamp(scale*Math.pow(1.25,steps),Math.min(0.25,fitScale()),4.0);
        if(next==scale)return;
        double gx=graphX(anchorX), gy=graphY(anchorY);
        scale=next;
        moveTo(anchorX-gx*scale,anchorY-gy*scale);
    }
    void moveTo(double newX,double newY) {
        autoFit=false;
        x=newX;y=newY;
        constrain();
    }
    private void constrain() {
        double spareX=width-contentWidth*scale, spareY=height-contentHeight*scale;
        x=Math.clamp(x,Math.min(0,spareX)-24,Math.max(0,spareX)+24);
        y=Math.clamp(y,Math.min(0,spareY)-18,Math.max(0,spareY)+18);
    }
}
