package adris.altoclef.ui;

import adris.altoclef.memory.MemoryScope;
import adris.altoclef.memory.MemoryStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.UUID;

public final class ArchiveReaderRegression {
    private static void require(boolean ok){if(!ok)throw new AssertionError("Title archive regression");}
    public static void run(Path root) throws Exception {
        var game=Files.createDirectories(root.resolve("配置 100%"));
        var save=Files.createDirectories(game.resolve("saves/测试 A"));
        var profile=UUID.randomUUID();
        var scope=MemoryScope.resolve(game,save,null,profile);
        try(var store=new MemoryStore(scope)) { }
        Path role=scope.role().resolve("memory.sqlite");
        var jdbc=new org.sqlite.JDBC();
        try(var db=jdbc.connect("jdbc:sqlite:"+role,new java.util.Properties());var q=db.createStatement()){
            q.execute("INSERT INTO lesson VALUES('g/test','保留退路','先确认可以换气')");
            q.execute("INSERT INTO lesson_link VALUES('g/test','e/BREATH')");
            q.execute("INSERT INTO entry VALUES('BREATH',1,0,1,0)");
            q.execute("INSERT INTO source VALUES('ev','BREATH',1,1)");
        }
        try(var db=jdbc.connect("jdbc:sqlite:"+scope.world().resolve("world_context.sqlite"),new java.util.Properties());var q=db.createStatement()){
            q.execute("INSERT INTO lesson VALUES('w/test','基地约定','保留门前水池')");
            q.execute("INSERT INTO lesson_link VALUES('w/test','g/test')");
            q.execute("INSERT INTO fact(id,state,label,dim,pos,detail,signal) VALUES('ev','seen','水面','overworld','1,2,3','换气','NONE')");
        }
        var mapper=new ObjectMapper(); var history=mapper.createObjectNode();history.putArray("summaries").add("旧任务摘要");
        var msgs=history.putArray("messages"); msgs.addObject().put("role","user").put("content","当前机器人状态:\n用户指令: 去村庄");
        msgs.addObject().put("role","assistant").put("content","已到达").put("reasoningContent","内部内容");
        msgs.addObject().put("role","tool").put("content","工具状态");
        mapper.writeValue(scope.world().resolve("dsh_context.json").toFile(),history);
        var world=ArchiveReader.worlds(game,profile.toString()).getFirst();
        var global=ArchiveReader.graph(role,null);
        require(global.nodes().stream().anyMatch(n->n.key().equals("e/BREATH")));
        require(global.nodes().stream().noneMatch(n->n.key().equals("f/ev")));
        require(ArchiveReader.graph(role,world).links().contains(new ArchiveReader.Link("f/ev","e/BREATH")));
        var combined=ArchiveReader.graph(role,world);
        require(global.links().contains(new ArchiveReader.Link("g/test","e/BREATH")));
        require(global.nodes().stream().noneMatch(n->n.key().equals("w/test")));
        require(combined.links().contains(new ArchiveReader.Link("w/test","g/test")));
        var chart=MemoryNetwork.build(combined,java.util.Set.of());
        require(chart.cards.size()==combined.nodes().size());
        var evidence=chart.edges.stream().filter(e->java.util.Set.of(e.a().node().key(),e.b().node().key())
                .equals(java.util.Set.of("e/BREATH","f/ev"))).findFirst().orElseThrow();
        require(evidence.a().x()!=evidence.b().x());
        for(var card:chart.cards){
            require(chart.at(card.x()+1,card.y()+1)==card);
            require(chart.at(card.x()+MemoryNetwork.W,card.y())==null);
        }
        require(chart.at(1,1)==null);
        var view=new GraphViewport();
        view.resize(200,120,chart.width,chart.height);
        require(view.x>=-1e-9 && view.y>=-1e-9);
        require(chart.width*view.scale+view.x<=200.000001 && chart.height*view.scale+view.y<=120.000001);
        var card=chart.cards.getFirst();
        double cx=card.x()+MemoryNetwork.W/2.0,cy=card.y()+MemoryNetwork.H/2.0;
        double mx=view.x+view.scale*cx,my=view.y+view.scale*cy;
        view.zoom(2,mx,my);
        require(Math.abs(view.graphX(mx)-cx)<1e-7 && Math.abs(view.graphY(my)-cy)<1e-7);
        require(chart.at(view.graphX(mx),view.graphY(my))==card);
        view.resize(192,110,100_000,200_000);
        view.fit();
        require(view.scale<0.01 && view.graphY(110)>=199999);
        view.resize(384,220,100_000,200_000);
        require(Math.abs(view.scale-0.0011)<1e-9);
        view.zoom(100,192,110);
        require(view.scale==4);
        view.zoom(-100,192,110);
        require(Math.abs(view.scale-0.0011)<1e-9);
        var folded=MemoryNetwork.build(combined,java.util.Set.of("存档事实"));
        require(folded.cards.stream().noneMatch(c->c.node().key().equals("f/ev")));
        var chat=ArchiveReader.history(world);
        require(chat.size()==3 && chat.get(1).body().equals("去村庄") && chat.get(2).body().equals("已到达"));
    }
}
