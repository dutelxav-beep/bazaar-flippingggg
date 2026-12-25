package xav.bazaarflips;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Mini lecteur NBT (sans dépendre de Minecraft) pour lire le champ item_bytes de l'API des enchères. */
final class Nbt {
    private Nbt() {}

    /** Décode un item_bytes (base64 + gzip + NBT). Retourne le compound racine, ou null si illisible. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> parse(String base64) {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(base64))))) {
            int type = in.readByte();
            if (type != 10) return null;
            in.readUTF(); // nom de la racine
            return (Map<String, Object>) read(in, 10);
        } catch (Exception e) {
            return null;
        }
    }

    private static Object read(DataInputStream in, int type) throws IOException {
        switch (type) {
            case 1: return (int) in.readByte();
            case 2: return (int) in.readShort();
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: return in.readFloat();
            case 6: return in.readDouble();
            case 7: { int n = in.readInt(); in.readNBytes(n); return null; }
            case 8: return in.readUTF();
            case 9: {
                int t = in.readByte(); int n = in.readInt();
                List<Object> l = new ArrayList<>();
                if (t == 0) return l;
                for (int i = 0; i < n; i++) l.add(read(in, t));
                return l;
            }
            case 10: {
                Map<String, Object> m = new HashMap<>();
                while (true) {
                    int t = in.readByte();
                    if (t == 0) break;
                    String name = in.readUTF();
                    m.put(name, read(in, t));
                }
                return m;
            }
            case 11: { int n = in.readInt(); in.readNBytes(n * 4); return null; }
            case 12: { int n = in.readInt(); in.readNBytes(n * 8); return null; }
            default: throw new IOException("tag inconnu " + type);
        }
    }
}
