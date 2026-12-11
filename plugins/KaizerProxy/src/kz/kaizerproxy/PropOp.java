package kz.kaizerproxy;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.UUID;

/**
 * One entity property update from KaizerCore (layout written by KaizerCore's {@code ProxyLink.Op#send}).
 *
 * @param target        0 = the viewer's own player entity, 1 = by UUID then Java id, 2 = by Java entity id
 * @param defPrefix     only applied when the Bedrock definition id starts with this ("" = any)
 * @param scale         scale override, NaN = none
 * @param fallbackScale scale used instead of the properties when the definition does not match, NaN = none
 * @param ids           property identifiers
 * @param floats        true where {@code values} holds a float's bits
 */
record PropOp(byte target, UUID uuid, int javaId, String defPrefix, float scale, float fallbackScale,
              String[] ids, boolean[] floats, int[] values) {

    static final byte TARGET_SELF = 0;
    static final byte TARGET_UUID = 1;
    static final byte TARGET_JAVA_ID = 2;

    static PropOp read(DataInputStream in) throws IOException {
        byte target = in.readByte();
        UUID uuid = null;
        int javaId = 0;
        if (target == TARGET_UUID) uuid = new UUID(in.readLong(), in.readLong());
        if (target != TARGET_SELF) javaId = in.readInt();
        String def = in.readUTF();
        float scale = in.readFloat();
        float fallback = in.readFloat();
        int n = in.readUnsignedShort();
        String[] ids = new String[n];
        boolean[] floats = new boolean[n];
        int[] values = new int[n];
        for (int i = 0; i < n; i++) {
            ids[i] = in.readUTF();
            floats[i] = in.readByte() == 1;
            values[i] = in.readInt();   // a float is written as its 4 bytes: same as its int bits
        }
        return new PropOp(target, uuid, javaId, def, scale, fallback, ids, floats, values);
    }
}
