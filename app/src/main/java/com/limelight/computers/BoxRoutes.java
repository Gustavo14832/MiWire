package com.limelight.computers;

import android.content.Context;
import com.limelight.nvstream.http.ComputerDetails.AddressTuple;
import java.util.ArrayList;
import org.json.JSONArray;

// Hikari0618 (Axixi) and V+ #983. Only remember addresses after a connected stream.
public final class BoxRoutes {
    private BoxRoutes() {}
    private static android.content.SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("box_routes_338", Context.MODE_PRIVATE);
    }

    public static synchronized ArrayList<AddressTuple> read(Context context, String id) {
        ArrayList<AddressTuple> out = new ArrayList<>();
        if (id == null || id.isEmpty()) return out;
        try {
            JSONArray a = new JSONArray(prefs(context).getString(id, "[]"));
            for (int i=0; i<Math.min(3,a.length()); i++) {
                JSONArray item = a.getJSONArray(i);
                int port = item.getInt(1);
                String host = item.getString(0);
                if (valid(host,port)) out.add(new AddressTuple(host,port));
            }
        } catch (org.json.JSONException ignored) {}
        return out;
    }

    static boolean valid(String host, int port) {
        return host != null && !host.isEmpty() && host.length() <= 255 &&
                host.matches("[a-zA-Z0-9.:%_\\-]+") && port > 0 && port <= 65535;
    }

    public static synchronized void save(Context context, String id, String host, int port) {
        if (id == null || id.isEmpty() || host == null) return;
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1,host.length()-1);
        if (!valid(host,port)) return;
        ArrayList<AddressTuple> routes = read(context,id);
        AddressTuple current = new AddressTuple(host,port);
        routes.remove(current);
        routes.add(0,current);
        JSONArray a = new JSONArray();
        for (int i=0;i<Math.min(3,routes.size());i++) {
            AddressTuple r = routes.get(i);
            a.put(new JSONArray().put(r.address).put(r.port));
        }
        prefs(context).edit().putString(id,a.toString()).apply();
    }

    public static synchronized void clear(Context context,String id) {
        if (id != null) prefs(context).edit().remove(id).apply();
    }
}
