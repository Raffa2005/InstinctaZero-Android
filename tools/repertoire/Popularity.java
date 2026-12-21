// Run with chesslib 1.3.7 and commons-lang3 on the classpath.
// java -cp <jars> Popularity.java lichess_elite_2025-11.zip app/src/main/assets/popularity.dat
// https://database.nikonoel.fr/lichess_elite_2025-11.zip (Lichess CC0 games).
// Big-endian sorted (SHA-256 prefix of legal-EP position, saturated game count).
import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.move.MoveList;
import java.io.*;
import java.util.*;
import java.util.zip.ZipFile;
import java.security.MessageDigest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

class Popularity {
    public static void main(String[] args) throws Exception {
        var counts = new HashMap<Long,Integer>();
        var digest = MessageDigest.getInstance("SHA-256");
        int games=0, skipped=0;
        try (ZipFile zip = new ZipFile(args[0]);
             var in = new BufferedReader(new InputStreamReader(zip.getInputStream(zip.entries().nextElement()), StandardCharsets.UTF_8))) {
            var line = new StringBuilder();
            for(String s; (s=in.readLine())!=null;) {
                if(s.startsWith("[")) continue;
                if(!s.isBlank()) {
                    if(line.length()<240) line.append(s).append(' ');
                    continue;
                }
                if(line.length()==0)continue;
                var text=line.toString();
                line.setLength(0);
                if(!text.startsWith("1. "))continue;
                var board=new Board();
                var seen=new HashSet<Long>();
                try {
                    var moves=new MoveList();
                    for(String token:text.split(" +")) {
                        if(token.endsWith("."))continue;
                        if(token.contains("-") && !token.startsWith("O"))break;
                        moves.addSanMove(token,moves.isEmpty(),true);
                        if(moves.size()==24)break;
                    }
                    for(var move:moves) {
                        if(!board.doMove(move))throw new IllegalArgumentException();
                        var fen=board.getFen(false,true);
                        seen.add(ByteBuffer.wrap(digest.digest(fen.getBytes(StandardCharsets.US_ASCII))).getLong());
                    }
                } catch(RuntimeException invalid) { skipped++;continue; }
                games++;
                for(long key:seen)counts.merge(key,1,Integer::sum);
            }
        }
        var sorted=new TreeMap<Long,Integer>();
        counts.forEach((key,n)->{if(n>=12)sorted.put(key,n);});
        System.out.println(games+" games; "+skipped+" skipped; "+sorted.size()+" positions");
        try(var out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(args[1])))) {
            for(var entry:sorted.entrySet()){
                out.writeLong(entry.getKey());
                out.writeShort(Math.min(65535,entry.getValue()));
            }
        }
    }
}
