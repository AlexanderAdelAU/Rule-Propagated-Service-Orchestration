import java.sql.*;
import java.nio.file.*;
import java.io.*;
/** Read the collected Monitor records after all hosts and Monitor have stopped. */
public class ExportBarberEvents {
    public static void main(String[] args) throws Exception {
        Class.forName("org.apache.derby.jdbc.EmbeddedDriver");
        try (Connection c = DriverManager.getConnection("jdbc:derby:" + Path.of(args[0]).toAbsolutePath());
             Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT tokenId, timestamp, eventType, fromPlace, toPlace, detail FROM CONSOLIDATED_TRANSITION_FIRINGS WHERE tokenId >= 1000000 AND tokenId < 2000000 ORDER BY timestamp, tokenId");
             PrintWriter out = new PrintWriter(Files.newBufferedWriter(Path.of(args[1])))) {
            out.println("token\ttimestamp\tevent\tfrom\tto\tdetail");
            while (r.next()) {
                out.print(r.getInt(1)); out.print("\t"); out.print(r.getLong(2));
                for (int i=3;i<=6;i++) {
                    String v=r.getString(i);
                    out.print("\t"); out.print(v==null?"":v.replace('\t',' ').replace('\n',' ').replace('\r',' '));
                }
                out.println();
            }
        }
    }
}
