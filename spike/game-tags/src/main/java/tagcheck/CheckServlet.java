// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
package tagcheck;

import com.inductiveautomation.ignition.common.alarming.AlarmEvent;
import com.inductiveautomation.ignition.common.alarming.AlarmFilter;
import com.inductiveautomation.ignition.common.browsing.BrowseFilter;
import com.inductiveautomation.ignition.common.browsing.Results;
import com.inductiveautomation.ignition.common.config.BoundPropertySet;
import com.inductiveautomation.ignition.common.gson.Gson;
import com.inductiveautomation.ignition.common.gson.JsonArray;
import com.inductiveautomation.ignition.common.gson.JsonElement;
import com.inductiveautomation.ignition.common.gson.JsonObject;
import com.inductiveautomation.ignition.common.gson.JsonParser;
import com.inductiveautomation.ignition.common.model.values.QualifiedValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.tags.browsing.NodeDescription;
import com.inductiveautomation.ignition.common.tags.config.BasicTagConfiguration;
import com.inductiveautomation.ignition.common.tags.config.CollisionPolicy;
import com.inductiveautomation.ignition.common.tags.config.TagConfiguration;
import com.inductiveautomation.ignition.common.tags.config.TagGson;
import com.inductiveautomation.ignition.common.tags.model.TagPath;
import com.inductiveautomation.ignition.common.tags.paths.parser.TagPathParser;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * providers: the gateway's tag providers. browse?path=[GameCStrike]Totals: a folder's nodes with
 * their values and quality. read?path=...: one tag. alarms: every alarm from [GameCStrike]. POST
 * apply?provider=GameCStrike: a tag JSON (alarms, event scripts) saved as edits of the tags, as
 * the Designer's tag editor saves them.
 */
public class CheckServlet extends HttpServlet {

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        GatewayContext ctx = GatewayHook.context;
        StringBuilder j = new StringBuilder();
        try {
            switch (op(req)) {
                case "/providers" -> {
                    j.append('[');
                    for (String n : ctx.getTagManager().getTagProviderNames()) {
                        j.append(j.length() > 1 ? "," : "").append(str(n));
                    }
                    j.append(']');
                }
                case "/browse" -> {
                    TagPath p = TagPathParser.parse(req.getParameter("path"));
                    Results<NodeDescription> r = ctx.getTagManager().browseAsync(p, new BrowseFilter()).get(10, TimeUnit.SECONDS);
                    j.append("{\"quality\":").append(str(String.valueOf(r.getResultQuality()))).append(",\"nodes\":[");
                    boolean first = true;
                    for (NodeDescription n : r.getResults()) {
                        QualifiedValue v = n.getCurrentValue();
                        j.append(first ? "" : ",").append("{\"name\":").append(str(n.getName()))
                                .append(",\"type\":").append(str(String.valueOf(n.getObjectType())))
                                .append(",\"dataType\":").append(str(String.valueOf(n.getDataType())))
                                .append(",\"value\":").append(str(v == null ? "null" : String.valueOf(v.getValue())))
                                .append(",\"quality\":").append(str(v == null ? "null" : String.valueOf(v.getQuality())))
                                .append(",\"children\":").append(n.hasChildren()).append('}');
                        first = false;
                    }
                    j.append("]}");
                }
                case "/read" -> {
                    List<TagPath> paths = new ArrayList<>();
                    for (String s : req.getParameterValues("path")) {
                        paths.add(TagPathParser.parse(s));
                    }
                    List<QualifiedValue> vals = ctx.getTagManager().readAsync(paths).get(10, TimeUnit.SECONDS);
                    j.append('{');
                    for (int i = 0; i < paths.size(); i++) {
                        QualifiedValue v = vals.get(i);
                        j.append(i > 0 ? "," : "").append(str(paths.get(i).toStringFull())).append(":{\"value\":")
                                .append(str(String.valueOf(v.getValue()))).append(",\"quality\":").append(str(String.valueOf(v.getQuality())))
                                .append(",\"timestamp\":").append(v.getTimestamp() == null ? "null" : v.getTimestamp().getTime()).append('}');
                    }
                    j.append('}');
                }
                case "/alarms" -> {
                    j.append('[');
                    boolean first = true;
                    for (AlarmEvent a : ctx.getAlarmManager().queryStatus(new AlarmFilter())) {
                        j.append(first ? "" : ",").append("{\"source\":").append(str(String.valueOf(a.getSource())))
                                .append(",\"name\":").append(str(a.getName()))
                                .append(",\"state\":").append(str(String.valueOf(a.getState())))
                                .append(",\"priority\":").append(str(String.valueOf(a.getPriority())))
                                .append(",\"displayPath\":").append(str(String.valueOf(a.getDisplayPath())))
                                .append(",\"activeTime\":").append(a.getActiveData() == null ? "null" : String.valueOf(a.getActiveData().getTimestamp()))
                                .append('}');
                        first = false;
                    }
                    j.append(']');
                }
                default -> {
                    resp.sendError(404);
                    return;
                }
            }
        } catch (Exception e) {
            j.setLength(0);
            j.append("{\"error\":").append(str(e.toString())).append('}');
        }
        write(resp, j);
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        StringBuilder j = new StringBuilder();
        try {
            if (!op(req).equals("/apply")) {
                resp.sendError(404);
                return;
            }
            String provider = req.getParameter("provider");
            String body = new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            Gson gson = TagGson.create();
            List<TagConfiguration> edits = new ArrayList<>();
            collect(gson, provider, JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("tags"), "", edits);
            List<QualityCode> r = GatewayHook.context.getTagManager().getTagProvider(provider)
                    .saveTagConfigsAsync(edits, CollisionPolicy.MergeOverwrite).get(30, TimeUnit.SECONDS);
            j.append("{\"edits\":").append(edits.size()).append(",\"result\":").append(str(String.valueOf(r))).append('}');
        } catch (Exception e) {
            j.append("{\"error\":").append(str(e.toString())).append('}');
        }
        write(resp, j);
    }

    private static void collect(Gson gson, String provider, JsonArray tags, String folder, List<TagConfiguration> out) throws IOException {
        for (JsonElement el : tags) {
            JsonObject o = el.getAsJsonObject();
            String name = o.get("name").getAsString();
            if (o.has("tags")) {
                collect(gson, provider, o.getAsJsonArray("tags"), folder + name + "/", out);
                continue;
            }
            BoundPropertySet props = gson.fromJson(o, BoundPropertySet.class);
            out.add(BasicTagConfiguration.createEdit(TagPathParser.parse("[" + provider + "]" + folder + name), props));
        }
    }

    private static String op(HttpServletRequest req) {
        String p = req.getPathInfo();
        if (p == null) {
            return "/providers";
        }
        String rest = p.startsWith("/cstrike-tagcheck") ? p.substring("/cstrike-tagcheck".length()) : p;
        return rest.isEmpty() || rest.equals("/") ? "/providers" : rest;
    }

    private static void write(HttpServletResponse resp, StringBuilder j) throws IOException {
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");
        resp.getWriter().write(j.toString());
    }

    private static String str(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }
}
