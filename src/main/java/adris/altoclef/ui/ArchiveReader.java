package adris.altoclef.ui;

import adris.altoclef.memory.Experience;
import com.fasterxml.jackson.core.*;
import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** Title-screen reads must never initialize, upgrade or write a game database. */
final class ArchiveReader {
    record World(String name, Path actor, Path history) {}
    record Node(String group, String key, String name, String detail) {}
    record Link(String a,String b) {}
    record Message(String role,String body) {}
    record Graph(List<Node> nodes,List<Link> links) {}
    static List<Path> directories(Path parent) throws IOException {
        if (!Files.isDirectory(parent)) return List.of();
        try (var paths=Files.list(parent)) { return paths.filter(Files::isDirectory).sorted().toList(); }
    }
    static List<World> worlds(Path game,String profile) throws IOException {
        var worlds=new ArrayList<World>();
        for (var save:directories(game.resolve("saves")))
            addWorld(worlds,save.getFileName().toString(),save.resolve("altoclef"),profile);
        for (var server:directories(game.resolve("altoclef/server_contexts")))
            for (var season:directories(server.resolve("seasons")))
                addWorld(worlds,"服务器 "+server.getFileName().toString().substring(0,Math.min(8,server.getFileName().toString().length()))+" · "+season.getFileName(),season,profile);
        return worlds;
    }
    private static void addWorld(List<World> worlds,String name,Path context,String profile) {
        Path actor=context.resolve("actors").resolve(profile);
        Path history=actor.resolve("dsh_context.json"), legacy=context.resolve("dsh_context.json");
        worlds.add(new World(name,actor,Files.exists(history)?history:legacy));
        if (Files.exists(history) && Files.exists(legacy)) worlds.add(new World(name+" · 旧记录",context,legacy));
    }
    private static Connection open(Path db) throws SQLException {
        return new org.sqlite.JDBC().connect("jdbc:sqlite:"+db.toUri().toASCIIString()+"?mode=ro",new Properties());
    }
    interface Row { void accept(ResultSet row) throws SQLException; }
    private static void rows(Connection db,String sql,Row read) throws SQLException {
        try(var s=db.createStatement(); var r=s.executeQuery(sql)) { while(r.next()) read.accept(r); }
    }
    private static void readLessons(Connection db,String group,List<Node> nodes,List<Link> links) throws SQLException {
        try(var s=db.createStatement();var r=s.executeQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='lesson'")){
            if(!r.next()) return;
        }
        rows(db,"SELECT id,title,body FROM lesson ORDER BY rowid DESC",r->nodes.add(new Node(group,r.getString(1),r.getString(2),r.getString(3))));
        rows(db,"SELECT a,b FROM lesson_link",r->links.add(new Link(r.getString(1),r.getString(2))));
    }
    static Graph graph(Path role,World world) throws SQLException {
        var nodes=new ArrayList<Node>();
        var links=new ArrayList<Link>();
        Set<String> facts=new HashSet<>();
        if (world!=null && Files.isRegularFile(world.actor.resolve("world_context.sqlite")))
            try(var db=open(world.actor.resolve("world_context.sqlite"))) {
                rows(db,"SELECT id,label,detail,state,dim,pos FROM fact ORDER BY rowid DESC",r->{
                    String key="f/"+r.getString(1); facts.add(key);
                    nodes.add(new Node("存档事实",key,r.getString(2),r.getString(3)+" · "+r.getString(4)+" · "+r.getString(5)+" "+r.getString(6)));
                });
                readLessons(db,"存档习得记忆",nodes,links);
                Set<String> tables=new HashSet<>();
                rows(db,"SELECT name FROM sqlite_master WHERE type='table'",r->tables.add(r.getString(1)));
                if(tables.contains("play_place"))
                    rows(db,"SELECT id,dim,x,y,z FROM play_place ORDER BY dim,x,y,z",r->{
                        String position=r.getInt(3)+", "+r.getInt(4)+", "+r.getInt(5);
                        nodes.add(new Node("游玩区域",r.getString(1),"区域 · "+position,
                                r.getString(2)+" · 16×16×16 区域起点 "+position));
                    });
                if(tables.contains("atlas")){
                    rows(db,"SELECT dim,x,z,at,summary FROM atlas WHERE summary<>'' ORDER BY dim,x,z",r->{
                        String key="atlas/"+r.getString(1)+"/"+r.getInt(2)+"/"+r.getInt(3);
                        nodes.add(new Node("地图摘要",key,"地形 · "+r.getString(4),r.getString(1)+" · "+r.getString(5)));
                    });
                }
                if(tables.contains("atlas_pin"))
                    rows(db,"SELECT dim,label,pos FROM atlas_pin ORDER BY dim,label",r->nodes.add(new Node("地图标点","p/"+nodes.size(),r.getString(2),r.getString(1)+" · "+r.getString(3))));
                rows(db,"SELECT name,dim,x,y,z FROM site ORDER BY name",r->nodes.add(new Node("地点","s/"+nodes.size(),r.getString(1),r.getString(2)+" · "+r.getInt(3)+", "+r.getInt(4)+", "+r.getInt(5))));
            }
        if (Files.isRegularFile(role)) try(var db=open(role)) {
            readLessons(db,"全局习得记忆",nodes,links);
            rows(db,"SELECT item,supports,counters,archived FROM entry ORDER BY supports DESC",r->{
                String id=r.getString(1), title=id, detail=id;
                try { var e=Experience.valueOf(id); title=e.topic+" · "+e.kind; detail=e.body; } catch(IllegalArgumentException ignored) {}
                nodes.add(new Node("全局经验","e/"+id,title,detail+" · 支持 "+r.getInt(2)+" / 反例 "+r.getInt(3)+(r.getInt(4)==0?"":" · 已归档")));
            });
            rows(db,"SELECT id,n FROM method ORDER BY n DESC",r->nodes.add(new Node("习得方法","m/"+r.getString(1),r.getString(1),"记录次数 "+r.getInt(2))));
            rows(db,"SELECT item,other FROM related WHERE item < other",r->links.add(new Link("e/"+r.getString(1),"e/"+r.getString(2))));
            if (!facts.isEmpty()) {
                rows(db,"SELECT event,item FROM source",r->{if(facts.contains("f/"+r.getString(1))) links.add(new Link("f/"+r.getString(1),"e/"+r.getString(2)));});
                rows(db,"SELECT event,method FROM method_source",r->{if(facts.contains("f/"+r.getString(1))) links.add(new Link("f/"+r.getString(1),"m/"+r.getString(2)));});
            }
        }
        for(var card:adris.altoclef.memory.SeedKnowledge.book().cards()){
            nodes.add(new Node("原始记忆","seed/"+card.id(),card.title(),card.fullText()));
            for(String related:card.related_ids()) links.add(new Link("seed/"+card.id(),"seed/"+related));
        }
        return new Graph(nodes,links);
    }
    static List<Message> history(World world) throws IOException {
        var messages=new ArrayList<Message>(); var summaries=new ArrayList<Message>();
        if (world==null || !Files.isRegularFile(world.history)) return messages;
        try(var p=new JsonFactory().createParser(world.history.toFile())) {
            if (p.nextToken()!=JsonToken.START_OBJECT) throw new IOException("对话记录格式无效");
            while(p.nextToken()==JsonToken.FIELD_NAME) {
                String field=p.currentName(); var token=p.nextToken();
                if (field.equals("summaries") && token==JsonToken.START_ARRAY) {
                    while(p.nextToken()!=JsonToken.END_ARRAY) { if(p.currentToken()==JsonToken.VALUE_STRING) summaries.add(new Message("历史摘要",p.getText())); else p.skipChildren(); }
                } else if (field.equals("messages") && token==JsonToken.START_ARRAY) {
                    while(p.nextToken()!=JsonToken.END_ARRAY) {
                        if(p.currentToken()!=JsonToken.START_OBJECT) { p.skipChildren(); continue; }
                        String role="",body="";
                        while(p.nextToken()==JsonToken.FIELD_NAME) {
                            String k=p.currentName(); var t=p.nextToken();
                            if(k.equals("role")) role=p.getValueAsString("");
                            else if(k.equals("content") && t==JsonToken.VALUE_STRING) body=p.getText();
                            else p.skipChildren();
                        }
                        if(role.equals("user") && body.contains("\n用户指令: ")) body=body.substring(body.lastIndexOf("\n用户指令: ")+7);
                        if ((role.equals("user") || role.equals("assistant")) && !body.isBlank())
                            messages.add(new Message(role.equals("user")?"玩家":"DeepClef",body));
                    }
                } else p.skipChildren();
            }
        }
        summaries.addAll(messages); return summaries;
    }
}
