package adris.altoclef.ui;

import adris.altoclef.Debug;
import adris.altoclef.Settings;
import adris.altoclef.util.helpers.ConfigHelper;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class DeepClefHub extends Screen {
    private static final int BG=0xff111a1b, PANEL=0xff1e2c2e, INK=0xffedf6ec, MUTED=0xffa4bbb5, MINT=0xff81dec2, GOLD=0xffeac081, LINE=0xff496963;
    private static final int TOP=77, ROW=24;
    private static final int LIST_TOP=TOP+21, SAVE_ROW=19;
    private static final String GRAPH_HELP="滚轮上下移动 · Shift＋滚轮横移 · 按住空白处拖动 · Ctrl＋滚轮缩放 · 点击节点查看详情";
    private List<FormattedCharSequence> graphHelpLines=List.of();
    private boolean draggingSide;
    private double thumbOffset;
    private final Screen parent;
    private final Settings settings;
    private final Path game;
    private final String profile;
    private final List<String> tabs=List.of("模型设置","记忆网络","对话历史");
    private List<ArchiveReader.World> worlds=List.of();
    private ArchiveReader.Graph graph=new ArchiveReader.Graph(List.of(),List.of());
    private List<ArchiveReader.Message> messages=List.of();
    private record Line(FormattedCharSequence text,int color) {}
    private final List<Line> lines=new ArrayList<>();
    private MemoryNetwork network=new MemoryNetwork();
    private double dragX,dragY;
    private double dragPanX,dragPanY;
    private final GraphViewport viewport=new GraphViewport();
    private final List<Button> zoomControls=new ArrayList<>();
    private final Map<String,Set<String>> neighbors=new HashMap<>();
    private ArchiveReader.Node selected;
    private final Set<String> folded=new HashSet<>();
    private int tab, sideTop, worldIndex=-1, revision, scroll, detailScroll;
    private boolean discovered,dragging,detail;
    private String status="";
    private final Map<String,Integer> groups=new LinkedHashMap<>();
    public DeepClefHub(Screen parent) {
        super(Component.literal("DeepClef 配置")); this.parent=parent;
        var mc=net.minecraft.client.Minecraft.getInstance();
        settings=Debug.jankModInstance.getModSettings(); game=mc.gameDirectory.toPath(); profile=mc.getUser().getProfileId().toString();
    }
    private Button button(String title,int x,int y,int w,int h,Runnable click) {
        return addRenderableWidget(Button.builder(Component.literal(title),b->click.run()).bounds(x,y,w,h).build());
    }
    private int side() { return Math.clamp(width/4,78,152); }
    private int canvas() { return side()+12; }
    private int tabWidth() { return Math.min(104,(width-(tab==1?158:32))/3); }
    private int sideBottom() { return height-18; }
    private int bottom() { return sideBottom()-Math.max(0,graphHelpLines.size()-1)*(font.lineHeight+1); }
    @Override protected void init() {
        draggingSide=false;
        graphHelpLines=List.of();
        if(tab==1)
            graphHelpLines=font.split(Component.literal(GRAPH_HELP),Math.max(1,width-canvas()-10));
        int w=tabWidth();
        for(int i=0;i<3;i++) {
            int idx=i; button(tabs.get(i),12+i*w,49,w-3,20,()->open(idx));
        }
        button("返回",width-54,12,42,18,this::onClose);
        if(tab==0) {
            int left=width/2-Math.min(222,(width-24)/2);
            int right=width-left, step=Math.clamp((bottom()-TOP-4)/3,28,44);
            for(int i=0;i<3;i++) {
                int row=i;
                button(value(i),right-99,TOP+5+i*step,90,20,()->cycle(row));
            }
        }
        zoomControls.clear();
        if(tab==1){
            int y=51;
            zoomControls.add(button("−",width-111,y,20,16,()->zoomAtCenter(-1)));
            zoomControls.add(button("+",width-89,y,20,16,()->zoomAtCenter(1)));
            zoomControls.add(button("适应窗口",width-66,y,56,16,viewport::fit));
            resizeCanvas();
        }
        if (!discovered) {
            discovered=true;
            CompletableFuture.supplyAsync(()->{
                try{return ArchiveReader.worlds(game,profile);} catch(Exception e){throw new CompletionException(e);}
            }).whenComplete((list,error)->minecraft.execute(()->{
                if(error!=null){status="存档目录读取失败";return;}
                worlds=list; if(tab!=0) open(tab);
            }));
        }
        wrapHistory();
    }
    private String value(int row) {
        if(row==0) return switch(String.valueOf(settings.thinkingDefault())) {case "QUICK"->"快速"; case "LOW"->"轻量";case "HIGH"->"深入";default->"自动";};
        if(row==1) return String.format(Locale.ROOT,"%,d",settings.contextWindow());
        return settings.getDeepSeekMaxSteps()+" 轮";
    }
    private int next(int n,int... choices) { for(int c:choices) if(c>n)return c; return choices[0]; }
    private void cycle(int row) {
        String effort=settings.thinkingDefault(); int window=settings.contextWindow(),rounds=settings.getDeepSeekMaxSteps();
        if(row==0) {var options=List.of("AUTO","QUICK","LOW","HIGH");effort=options.get((options.indexOf(effort)+1)%4);}
        if(row==1) window=next(window,32000,64000,128000,256000,512000,1000000);
        if(row==2) rounds=next(rounds,40,80,160,240,400);
        settings.configureAgent(effort,window,rounds);
        ConfigHelper.saveConfig(Settings.SETTINGS_PATH,settings);
        rebuildWidgets();
    }
    private void open(int page) {
        tab=page; revision++; graph=new ArchiveReader.Graph(List.of(),List.of()); messages=List.of();
        network=new MemoryNetwork();groups.clear(); folded.clear();dragging=false;selected=null; detail=false;scroll=0;viewport.fit();
        if(page==2 && worldIndex<0 && !worlds.isEmpty()) worldIndex=0;
        var world=worldIndex<0?null:worlds.get(worldIndex);
        status="正在读取…"; rebuildWidgets();
        if(page==1) load(()->ArchiveReader.graph(game.resolve("altoclef/memory").resolve(profile).resolve("memory.sqlite"),world),
                data->{
                    graph=data; neighbors.clear();
                    for(var link:data.links()){
                        neighbors.computeIfAbsent(link.a(),k->new HashSet<>()).add(link.b());
                        neighbors.computeIfAbsent(link.b(),k->new HashSet<>()).add(link.a());
                    }
                    layoutGraph();
                });
        if(page==2) load(()->ArchiveReader.history(world),data->{messages=data;wrapHistory();});
    }
    private <T> void load(Callable<T> read, Consumer<T> apply) {
        int id=revision;
        CompletableFuture.supplyAsync(()->{try{return read.call();}catch(Exception ex){throw new CompletionException(ex);}})
                .whenComplete((result,error)->minecraft.execute(()->{
                    if(id!=revision || minecraft.gui.screen()!=this) return;
                    status=error==null?"":"读取失败，请检查存档文件"; if(error==null)apply.accept(result);
                }));
    }
    private void wrapHistory() {
        lines.clear(); if(tab!=2)return;
        for(var m:messages) {
            lines.add(new Line(Component.literal(m.role()).getVisualOrderText(),m.role().equals("玩家")?GOLD:MINT));
            for(var text:font.split(Component.literal(m.body()),Math.max(40,width-canvas()-30))) lines.add(new Line(text,INK));
            lines.add(new Line(Component.empty().getVisualOrderText(),INK));
        }
        scroll=Math.clamp(scroll,0,maxScroll());
    }
    private int maxScroll(){return Math.max(0,lines.size()*12-(bottom()-TOP-16));}
    private void layoutGraph() {
        groups.clear();
        for(var n:graph.nodes())groups.computeIfAbsent(n.group(),k->12+groups.size()*88);
        network=MemoryNetwork.build(graph,folded);
        resizeCanvas();
    }
    private void resizeCanvas(){
        viewport.resize(width-10-canvas(),bottom()-TOP,Math.max(network.width,12+groups.size()*88),Math.max(network.height,38));
    }
    private void zoomAtCenter(int steps){
        viewport.zoom(steps,(width-10-canvas())/2.0,(bottom()-TOP)/2.0);
    }
    private void label(GuiGraphicsExtractor g,String s,int x,int y,int color,int limit){
        String shown=font.width(s)>limit?font.plainSubstrByWidth(s,Math.max(0,limit-font.width("…")))+"…":s;
        g.text(font,Component.literal(shown).getVisualOrderText(),x,y,color);
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float dt) {
        g.fill(0,0,width,height,BG);g.fill(0,0,width,42,PANEL);g.fill(0,41,width,42,LINE);
        g.blit(Identifier.parse("altoclef:icon.png"),12,5,44,37,0f,1f,0f,1f);
        label(g,"DeepClef",51,8,INK,width-116);
        label(g,"Don't Just Automate. Think.   ·   Cymew",51,24,MUTED,width-110);
        int w=tabWidth();
        g.fill(12+tab*w,70,9+(tab+1)*w,72,MINT);
        if(tab==0){
            int left=width/2-Math.min(222,(width-24)/2),step=Math.clamp((bottom()-TOP-4)/3,28,44);
            String[] titles={"默认思考强度","上下文窗口","任务努力度"};
            String[] desc={"助手接到任务时的推理强度","用于触发对话压缩的 token 容量","每个助手任务最多调用模型的轮数"};
            for(int i=0;i<3;i++){int y=TOP+i*step;
                g.fill(left,y,width-left,y+step-2,PANEL);label(g,titles[i],left+9,y+4,INK,width-2*left-118);
                label(g,desc[i],left+9,y+16,MUTED,width-2*left-118);}
        }else{
            sidebar(g);int left=canvas();
            g.fill(left,TOP,width-10,bottom(),PANEL);g.enableScissor(left,TOP,width-10,bottom());
            if(!status.isEmpty()) label(g,status,left+8,TOP+10,MUTED,width-left-25);
            else if(tab==1)drawGraph(g,mx,my);
            else if(lines.isEmpty())label(g,"此存档暂无已保存的对话",left+8,TOP+12,MUTED,width-left-25);
            else for(int i=scroll/12;i<lines.size();i++){
                int y=TOP+8+i*12-scroll;if(y>=bottom())break;
                g.text(font,lines.get(i).text,left+8,y,lines.get(i).color);
            }
            g.disableScissor();
            String hint=tab==1 ? (detail ? "滚轮阅读详情 · 点击返回图谱" : "拖动空白处 · Shift＋滚轮横移 · 点击节点查看详情")
                    : (messages.isEmpty() ? "" : messages.size()+" 条记录 · 滚轮翻阅");
            boolean zoomVisible=tab==1 && !detail && status.isEmpty();
            for(Button button:zoomControls)button.visible=zoomVisible;
            if(zoomVisible){
                double percent=viewport.scale*100;
                String pct=percent<1?"<1%":Math.round(percent)+"%";
                label(g,pct,width-116-font.width(pct),55,MUTED,font.width(pct));
                int y=bottom()+4;
                for(var line:graphHelpLines){
                    g.text(font,line,left,y,MUTED);
                    y+=font.lineHeight+1;
                }
            }else label(g,hint,left,bottom()+4,MUTED,width-left-10);
        }
        super.extractRenderState(g,mx,my,dt);
    }
    @Override public void extractBackground(GuiGraphicsExtractor g,int mx,int my,float dt) {}
    private int trackHeight(){return Math.max(0,sideBottom()-2-LIST_TOP);}
    private int slots(){return (trackHeight()+2)/SAVE_ROW;}
    private int maxSideTop(){return Math.max(0,count()-slots());}
    private boolean hasScrollbar(){return slots()>0 && maxSideTop()>0;}
    private int thumbHeight(){return Math.max(10,(int)Math.round((double)trackHeight()*slots()/count()));}
    private int thumbTop(){
        return LIST_TOP+(int)Math.round((double)(trackHeight()-thumbHeight())*sideTop/maxSideTop());
    }
    private void dragThumb(double y){
        int travel=trackHeight()-thumbHeight();
        if(travel>0){
            double fraction=Math.clamp((y-LIST_TOP-thumbOffset)/travel,0,1);
            sideTop=(int)Math.round(fraction*maxSideTop());
        }
    }
    private int count(){return worlds.size()+(tab==1?1:0);}
    private void shiftSide(int n){sideTop=Math.clamp(sideTop+n,0,maxSideTop());}
    private void sidebar(GuiGraphicsExtractor g){
        shiftSide(0);g.fill(10,TOP,side()+6,sideBottom(),PANEL);
        int rowRight=hasScrollbar()?side()-4:side()+4;
        label(g,tab==1?"全局 + 所选存档":"选择存档",16,TOP+6,MUTED,side()-14);
        for(int i=0;i<slots() && sideTop+i<count();i++){
            int id=sideTop+i-(tab==1?1:0),y=LIST_TOP+i*SAVE_ROW;
            if(id==worldIndex){g.fill(12,y,rowRight,y+17,0xff314e48);g.fill(12,y,14,y+17,MINT);}
            label(g,id<0?"全局记忆":worlds.get(id).name(),17,y+4,INK,rowRight-19);
        }
        if(hasScrollbar()){
            int x=side()-1, top=thumbTop();
            g.fill(x,LIST_TOP,x+4,LIST_TOP+trackHeight(),LINE);
            g.fill(x,top,x+4,top+thumbHeight(),draggingSide?INK:MINT);
        }
    }
    private void drawGraph(GuiGraphicsExtractor g,int mx,int my){
        if(detail && selected!=null){
            label(g,"‹ 返回图谱",canvas()+8,TOP+7,MINT,110);
            var parts=detailLines();
            for(int i=detailScroll;i<parts.size() && TOP+29+(i-detailScroll)*12<bottom();i++)
                g.text(font,parts.get(i),canvas()+9,TOP+29+(i-detailScroll)*12,INK);
            return;
        }
        var pose=g.pose();
        pose.pushMatrix();
        try {
            pose.translate((float)(canvas()+viewport.x),(float)(TOP+viewport.y));
            pose.scale((float)viewport.scale,(float)viewport.scale);
            drawNetwork(g,mx,my);
        } finally { pose.popMatrix(); }
    }
    private void drawNetwork(GuiGraphicsExtractor g,int mx,int my){
        double left=viewport.graphX(0), right=viewport.graphX(width-10-canvas());
        double top=viewport.graphY(0), bottomEdge=viewport.graphY(bottom()-TOP);
        for(var e:groups.entrySet()){
            int gx=e.getValue();
            g.fill(gx,10,gx+84,28,folded.contains(e.getKey())?BG:0xff325148);
            label(g,(folded.contains(e.getKey())?"+ ":"− ")+e.getKey(),gx+4,15,MINT,76);
        }
        var hover=mx>=canvas() && mx<width-10 && my>=TOP && my<bottom()?network.at(viewport.graphX(mx-canvas()),viewport.graphY(my-TOP)):null;
        var peers=hover==null?Set.<String>of():neighbors.getOrDefault(hover.node().key(),Set.of());
        for(var edge:network.edges) drawEdge(g,edge,left,right,top,bottomEdge,LINE);
        if(hover!=null) for(var edge:network.edges) if(edge.a()==hover || edge.b()==hover) drawEdge(g,edge,left,right,top,bottomEdge,GOLD);
        for(var c:network.cards){
            int cx=c.x(),cy=c.y();
            if(cx>right || cx+MemoryNetwork.W<left || cy>bottomEdge || cy+MemoryNetwork.H<top)continue;
            boolean peer=peers.contains(c.node().key());
            g.fill(cx,cy,cx+MemoryNetwork.W,cy+MemoryNetwork.H,c==hover?0xff426756:peer?0xff554938:0xff2f4042);
            g.fill(cx,cy,cx+2,cy+MemoryNetwork.H,c==hover?MINT:peer?GOLD:LINE);
            label(g,c.node().group(),cx+6,cy+3,MUTED,MemoryNetwork.W-12);
            label(g,c.node().name(),cx+6,cy+16,INK,MemoryNetwork.W-12);
        }
    }
    private void drawEdge(GuiGraphicsExtractor g,MemoryNetwork.Edge edge,double left,double right,double top,double bottomEdge,int color){
        var a=edge.a();var b=edge.b();
        if(a.x()>b.x()){a=edge.b();b=edge.a();}
        int ay=a.y()+MemoryNetwork.H/2,by=b.y()+MemoryNetwork.H/2;
        if(Math.min(ay,by)>bottomEdge || Math.max(ay,by)<top)return;
        int start=a.x()+MemoryNetwork.W;
        int end=b.x()+(a.x()==b.x()?MemoryNetwork.W:0);
        int bend=start+8+Math.floorMod(a.y()/MemoryNetwork.ROW+b.y()/MemoryNetwork.ROW,7)*3;
        if(Math.min(start,end)>right || Math.max(end,bend)<left)return;
        g.horizontalLine(Math.min(start,bend),Math.max(start,bend),ay,color);
        g.verticalLine(bend,Math.min(ay,by),Math.max(ay,by),color);
        g.horizontalLine(Math.min(end,bend),Math.max(end,bend),by,color);
    }
    private List<FormattedCharSequence> detailLines(){
        StringBuilder body=new StringBuilder(selected.name()).append("\n\n").append(selected.detail());
        var keys=new HashSet<String>();
        for(var edge:graph.links()){
            if(edge.a().equals(selected.key()))keys.add(edge.b());
            if(edge.b().equals(selected.key()))keys.add(edge.a());
        }
        if(!keys.isEmpty()){body.append("\n\n关联记忆");for(var n:graph.nodes())if(keys.contains(n.key()))body.append("\n• ").append(n.name());}
        return font.split(Component.literal(body.toString()),Math.max(40,width-canvas()-30));
    }
    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice){
        if(e.button()!=com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT || tab==0 || e.y()<TOP || e.y()>=sideBottom())return super.mouseClicked(e,twice);
        if(hasScrollbar() && e.x()>=side()-4 && e.x()<=side()+6 && e.y()>=LIST_TOP && e.y()<LIST_TOP+trackHeight()){
            double offset=e.y()-thumbTop();
            thumbOffset=offset>=0 && offset<thumbHeight()?offset:thumbHeight()/2.0;
            draggingSide=true;
            dragThumb(e.y());
            return true;
        }
        if(e.x()>=10 && e.x()<(hasScrollbar()?side()-4:side()+6) && e.y()>=LIST_TOP && e.y()<LIST_TOP+slots()*SAVE_ROW){
            int id=(int)(e.y()-LIST_TOP)/SAVE_ROW+sideTop;
            if(id<count()){worldIndex=id-(tab==1?1:0);open(tab);} return true;
        }
        if(tab==1 && e.y()<bottom() && e.x()>=canvas() && e.x()<width-10){
            if(detail){detail=false;return true;}
            double x=viewport.graphX(e.x()-canvas()),y=viewport.graphY(e.y()-TOP);
            for(var group:groups.entrySet())if(x>=group.getValue() && x<group.getValue()+84 && y>=10 && y<28){
                if(!folded.add(group.getKey()))folded.remove(group.getKey());layoutGraph();return true;
            }
            var hit=network.at(x,y);
            if(hit!=null){selected=hit.node();detail=true;detailScroll=0;return true;}
            dragging=true;dragX=e.x();dragY=e.y();dragPanX=viewport.x;dragPanY=viewport.y;
            return true;
        }
        return super.mouseClicked(e,twice);
    }
    @Override public boolean mouseDragged(MouseButtonEvent e,double dx,double dy){
        if(draggingSide){dragThumb(e.y());return true;}
        if(dragging){
            viewport.moveTo(dragPanX+e.x()-dragX, dragPanY+e.y()-dragY);return true;
        }
        return super.mouseDragged(e,dx,dy);
    }
    @Override public boolean mouseReleased(MouseButtonEvent e){
        if(draggingSide){draggingSide=false;return true;}
        if(dragging){dragging=false;return true;}
        return super.mouseReleased(e);
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        if(tab!=0 && x>=10 && x<=side()+6 && y>=TOP && y<sideBottom()){
            shiftSide((int)-Math.signum(dy));
            return true;
        }
        if(tab!=0 && x>=canvas() && y>=TOP && y<bottom()){
            if(tab==2) scroll=Math.clamp(scroll-(int)(dy*32),0,maxScroll());
            else if(detail) detailScroll=Math.clamp(detailScroll-(int)(dy*3),0,Math.max(0,detailLines().size()-1));
            else {
                if(x>=width-10)return false;
                if(minecraft.hasControlDown())viewport.zoom(dy,x-canvas(),y-TOP);
                else {
                    boolean shift=minecraft.hasShiftDown();
                    viewport.moveTo(viewport.x+(dx+(shift?dy:0))*32,viewport.y+(shift?0:dy)*32);
                }
            }
            return true;
        }
        return super.mouseScrolled(x,y,dx,dy);
    }
    @Override public void onClose(){revision++;minecraft.gui.setScreen(parent);}
}
