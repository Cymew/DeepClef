package adris.altoclef.ui;

import java.util.*;

/** Lay out each connected component in columns of increasing graph distance. */
final class MemoryNetwork {
    static final int W=126,H=28, COLUMN=182, ROW=46;
    record Card(ArchiveReader.Node node,int x,int y) {
        boolean contains(double px,double py){return px>=x && px<x+W && py>=y && py<y+H;}
    }
    record Edge(Card a,Card b) {}
    final List<Card> cards=new ArrayList<>();
    final List<Edge> edges=new ArrayList<>();
    int width,height;
    private void place(ArchiveReader.Node node,int col,int y,Map<String,Card> placed) {
        var card=new Card(node,12+col*COLUMN,y);
        cards.add(card);placed.put(node.key(),card);
        width=Math.max(width,card.x()+W+28); height=Math.max(height,y+H+16);
    }
    static MemoryNetwork build(ArchiveReader.Graph graph,Set<String> folded) {
        var out=new MemoryNetwork();
        Map<String,ArchiveReader.Node> nodes=new LinkedHashMap<>();
        Map<String,Set<String>> adj=new HashMap<>();
        for(var n:graph.nodes())if(!folded.contains(n.group())){
            nodes.put(n.key(),n);adj.put(n.key(),new LinkedHashSet<>());
        }
        for(var e:graph.links())if(adj.containsKey(e.a()) && adj.containsKey(e.b()) && !e.a().equals(e.b())){
            adj.get(e.a()).add(e.b());adj.get(e.b()).add(e.a());
        }
        var placed=new HashMap<String,Card>();
        var seen=new HashSet<String>();
        int top=40;
        for(var root:nodes.keySet()){
            if(adj.get(root).isEmpty() || !seen.add(root))continue;
            List<List<String>> columns=new ArrayList<>();
            List<String> layer=List.of(root);
            int rows=1;
            while(!layer.isEmpty()){
                columns.add(layer);rows=Math.max(rows,layer.size());
                List<String> next=new ArrayList<>();
                for(String id:layer)for(String peer:adj.get(id))if(seen.add(peer))next.add(peer);
                layer=next;
            }
            for(int col=0;col<columns.size();col++){
                var ids=columns.get(col);
                for(int i=0;i<ids.size();i++)out.place(nodes.get(ids.get(i)),col,top+(rows-ids.size())*ROW/2+i*ROW,placed);
            }
            top+=rows*ROW+12;
        }
        int isolated=0;
        for(var n:nodes.values())if(adj.get(n.key()).isEmpty()){
            out.place(n,isolated%3,top+isolated/3*ROW,placed);isolated++;
        }
        for(var n:adj.entrySet())for(String peer:n.getValue())if(n.getKey().compareTo(peer)<0)
            out.edges.add(new Edge(placed.get(n.getKey()),placed.get(peer)));
        return out;
    }
    Card at(double x,double y){
        for(var card:cards)if(card.contains(x,y))return card;
        return null;
    }
}
