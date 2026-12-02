package com.airport.ai.simulator;

import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class MobileRobotDriver implements CapabilityDriver {
    @org.springframework.beans.factory.annotation.Autowired
    private SimulatorProperties properties = new SimulatorProperties();
    public MobileRobotDriver() {}
    public MobileRobotDriver(SimulatorProperties properties) {
        if (properties != null) this.properties = properties;
    }
    @Override public String deviceType() { return "MOBILE_ROBOT"; }
    @Override public Set<String> capabilities() { return Set.of("CAP_NAVIGATION", "CAP_ESCORT", "CAP_NOTIFICATION", "CAP_INFO_DISPLAY"); }

    @Override
    public Map<String, Object> execute(String capabilityType, Map<String, Object> input) {
        return switch (capabilityType) {
            case "CAP_NAVIGATION" -> navigation(input);
            case "CAP_ESCORT" -> escort(input);
            case "CAP_NOTIFICATION" -> notification(input);
            case "CAP_INFO_DISPLAY" -> display(input);
            default -> throw new IllegalArgumentException("移动服务机器人不支持能力 " + capabilityType);
        };
    }

    // V36 2000x600 室内地图走廊折线与不可通行商铺区（与前端 terminalMap.js 完全一致）
    private static final List<List<double[]>> CORRIDOR_POLYLINES = List.of(
            List.of(new double[]{239, 115}, new double[]{482, 115}, new double[]{719, 115}, new double[]{1028, 115}, new double[]{1257, 115}, new double[]{1685, 115}),
            List.of(new double[]{1028, 115}, new double[]{1028, 170}, new double[]{1038, 235}),
            List.of(new double[]{1038, 235}, new double[]{1038, 288}, new double[]{1038, 341}),
            List.of(new double[]{1038, 341}, new double[]{1038, 425}, new double[]{1036, 520}),
            List.of(new double[]{311, 425}, new double[]{520, 425}, new double[]{858, 425}, new double[]{1038, 425}, new double[]{1164, 425}, new double[]{1420, 425}, new double[]{1660, 425}, new double[]{1877, 425}),
            List.of(new double[]{239, 115}, new double[]{239, 56}),
            List.of(new double[]{482, 115}, new double[]{482, 57}),
            List.of(new double[]{719, 115}, new double[]{719, 56}),
            List.of(new double[]{1028, 115}, new double[]{1022, 57}),
            List.of(new double[]{1257, 115}, new double[]{1257, 56}),
            List.of(new double[]{1685, 115}, new double[]{1685, 56}),
            List.of(new double[]{311, 425}, new double[]{311, 520}),
            List.of(new double[]{1877, 425}, new double[]{1877, 520})
    );

    private static final double[][] BLOCKED_RECTS = {
            {40, 235, 880, 341},   // REG_SHOP_BLOCK_W
            {1196, 235, 1960, 341} // REG_SHOP_BLOCK_E
    };

    @Override
    public List<SimulatorProtocol.Location> routeLocations(String capabilityType, Map<String, Object> input,
                                                           SimulatorProtocol.Location current, Map<String, Object> output) {
        if (!Set.of("CAP_NAVIGATION", "CAP_ESCORT").contains(capabilityType)) return List.of();
        String target = required(input, "targetLocation").trim();
        var point = resolveTargetPoint(target);
        if (point == null || point.size() != 2) throw new IllegalArgumentException("目标位置未标定: " + target);
        double targetX = point.get(0), targetY = point.get(1);
        if (targetX < 0 || targetX > 2000 || targetY < 0 || targetY > 6895) {
            throw new IllegalArgumentException("目标坐标超出候机楼底图范围");
        }
        double startX = current.x().doubleValue();
        double startY = current.y().doubleValue();
        boolean trackIsolationZone = "隔离区内".equals(current.zone()) || "隔离区外".equals(current.zone());

        List<double[]> anchors;
        List<Double> pickupPoint = null;
        Object rawPickup = input.get("pickupLocation");
        if (rawPickup != null && !String.valueOf(rawPickup).isBlank()) {
            pickupPoint = resolveTargetPoint(String.valueOf(rawPickup).trim());
        } else if (input.get("pickupX") instanceof Number px && input.get("pickupY") instanceof Number py) {
            pickupPoint = List.of(px.doubleValue(), py.doubleValue());
        }
        if (pickupPoint != null && pickupPoint.size() == 2) {
            double px = pickupPoint.get(0), py = pickupPoint.get(1);
            boolean awayFromStart = Math.hypot(px - startX, py - startY) > 25.0;
            boolean awayFromTarget = Math.hypot(px - targetX, py - targetY) > 25.0;
            if (awayFromStart && awayFromTarget) {
                List<double[]> leg1 = computeCorridorAnchors(new double[]{startX, startY}, new double[]{px, py});
                List<double[]> leg2 = computeCorridorAnchors(new double[]{px, py}, new double[]{targetX, targetY});
                anchors = new ArrayList<>(leg1);
                if (!leg2.isEmpty()) anchors.addAll(leg2.subList(1, leg2.size()));
            } else {
                anchors = computeCorridorAnchors(new double[]{startX, startY}, new double[]{targetX, targetY});
            }
        } else {
            anchors = computeCorridorAnchors(new double[]{startX, startY}, new double[]{targetX, targetY});
        }
        List<double[]> densePoints = densifyPolyline(anchors, 24);
        List<SimulatorProtocol.Location> path = new ArrayList<>(densePoints.size());
        for (double[] wp : densePoints) {
            String z = trackIsolationZone ? (wp[1] < 235.0 ? "隔离区内" : "隔离区外") : current.zone();
            path.add(new SimulatorProtocol.Location(
                    java.math.BigDecimal.valueOf(Math.round(wp[0] * 100.0) / 100.0),
                    java.math.BigDecimal.valueOf(Math.round(wp[1] * 100.0) / 100.0),
                    z));
        }
        return path;
    }

    private static List<double[]> computeCorridorAnchors(double[] start, double[] end) {
        List<double[]> nodes = new ArrayList<>();
        List<List<int[]>> adj = new ArrayList<>();
        for (List<double[]> poly : CORRIDOR_POLYLINES) {
            int prevIdx = -1;
            for (double[] pt : poly) {
                int idx = nodes.size();
                nodes.add(pt);
                adj.add(new ArrayList<>());
                if (prevIdx >= 0) {
                    int w = (int) Math.round(Math.hypot(pt[0] - nodes.get(prevIdx)[0], pt[1] - nodes.get(prevIdx)[1]) * 100);
                    adj.get(prevIdx).add(new int[]{idx, w});
                    adj.get(idx).add(new int[]{prevIdx, w});
                }
                prevIdx = idx;
            }
        }
        for (int i = 0; i < nodes.size(); i++) {
            for (int j = i + 1; j < nodes.size(); j++) {
                double d = Math.hypot(nodes.get(i)[0] - nodes.get(j)[0], nodes.get(i)[1] - nodes.get(j)[1]);
                if (d <= 120.0 && !segmentCrossesBlockedRects(nodes.get(i), nodes.get(j))) {
                    int w = (int) Math.round(d * 100);
                    adj.get(i).add(new int[]{j, w});
                    adj.get(j).add(new int[]{i, w});
                }
            }
        }

        int nStart = nearestNode(nodes, start);
        int nEnd = nearestNode(nodes, end);
        List<Integer> chain = dijkstra(nodes.size(), adj, nStart, nEnd);

        List<double[]> raw = new ArrayList<>();
        raw.add(start);
        for (int idx : chain) raw.add(nodes.get(idx));
        raw.add(end);

        List<double[]> deduped = new ArrayList<>();
        for (double[] pt : raw) {
            if (deduped.isEmpty()) {
                deduped.add(pt);
            } else {
                double[] last = deduped.get(deduped.size() - 1);
                if (Math.hypot(last[0] - pt[0], last[1] - pt[1]) > 4.0) {
                    deduped.add(pt);
                }
            }
        }
        if (deduped.size() < 2) deduped.add(end);
        return deduped;
    }

    private static boolean segmentCrossesBlockedRects(double[] a, double[] b) {
        for (int s = 0; s <= 6; s++) {
            double t = s / 6.0;
            double x = a[0] + (b[0] - a[0]) * t;
            double y = a[1] + (b[1] - a[1]) * t;
            for (double[] r : BLOCKED_RECTS) {
                if (x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3]) return true;
            }
        }
        return false;
    }

    private static int nearestNode(List<double[]> nodes, double[] pt) {
        int best = 0;
        double bestD = Double.POSITIVE_INFINITY;
        for (int i = 0; i < nodes.size(); i++) {
            double d = Math.hypot(nodes.get(i)[0] - pt[0], nodes.get(i)[1] - pt[1]);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    private static List<Integer> dijkstra(int n, List<List<int[]>> adj, int start, int end) {
        double[] dist = new double[n];
        int[] prev = new int[n];
        boolean[] vis = new boolean[n];
        java.util.Arrays.fill(dist, Double.POSITIVE_INFINITY);
        java.util.Arrays.fill(prev, -1);
        dist[start] = 0;
        for (int k = 0; k < n; k++) {
            int cur = -1;
            double curD = Double.POSITIVE_INFINITY;
            for (int i = 0; i < n; i++) {
                if (!vis[i] && dist[i] < curD) { curD = dist[i]; cur = i; }
            }
            if (cur < 0 || cur == end) break;
            vis[cur] = true;
            for (int[] edge : adj.get(cur)) {
                double nd = dist[cur] + edge[1] / 100.0;
                if (!vis[edge[0]] && nd < dist[edge[0]]) {
                    dist[edge[0]] = nd;
                    prev[edge[0]] = cur;
                }
            }
        }
        if (!Double.isFinite(dist[end])) return List.of();
        List<Integer> chain = new ArrayList<>();
        for (int p = end; p >= 0; p = prev[p]) chain.add(0, p);
        return chain;
    }

    private static double polylineLength(List<double[]> pts) {
        double sum = 0;
        for (int i = 0; i < pts.size() - 1; i++) {
            sum += Math.hypot(pts.get(i + 1)[0] - pts.get(i)[0], pts.get(i + 1)[1] - pts.get(i)[1]);
        }
        return sum;
    }

    private static List<double[]> densifyPolyline(List<double[]> anchors, int steps) {
        List<double[]> out = new ArrayList<>();
        if (anchors.size() < 2) return out;
        double[] segLen = new double[anchors.size() - 1];
        double total = 0;
        for (int i = 0; i < segLen.length; i++) {
            segLen[i] = Math.hypot(anchors.get(i + 1)[0] - anchors.get(i)[0], anchors.get(i + 1)[1] - anchors.get(i)[1]);
            total += segLen[i];
        }
        if (total < 1e-6) {
            for (int i = 0; i < steps; i++) out.add(anchors.get(anchors.size() - 1));
            return out;
        }
        for (int s = 1; s <= steps; s++) {
            double targetDist = total * s / steps;
            double acc = 0;
            for (int i = 0; i < segLen.length; i++) {
                double nextAcc = acc + segLen[i];
                if (targetDist <= nextAcc + 1e-6 || i == segLen.length - 1) {
                    double ratio = segLen[i] <= 1e-6 ? 1.0 : Math.min(1.0, Math.max(0.0, (targetDist - acc) / segLen[i]));
                    double x = anchors.get(i)[0] + (anchors.get(i + 1)[0] - anchors.get(i)[0]) * ratio;
                    double y = anchors.get(i)[1] + (anchors.get(i + 1)[1] - anchors.get(i)[1]) * ratio;
                    out.add(new double[]{x, y});
                    break;
                }
                acc = nextAcc;
            }
        }
        return out;
    }

    private List<Double> resolveTargetPoint(String target) {
        var direct = properties.getLandmarks().get(target);
        if (direct != null && direct.size() == 2) return direct;
        // 支持形如 "4号登机口(GATE_04)" 提取括号内的标准点位编码
        int open = target.indexOf('('), close = target.indexOf(')', open + 1);
        if (open < 0) { open = target.indexOf('（'); close = target.indexOf('）', open + 1); }
        if (open >= 0 && close > open + 1) {
            String inner = target.substring(open + 1, close).trim();
            var byCode = properties.getLandmarks().get(inner);
            if (byCode != null && byCode.size() == 2) return byCode;
        }
        // 自动折叠超出当前规定范围的登机口/出入口编号（如 20号登机口 / H16 / 5号门）
        var gateM = java.util.regex.Pattern.compile("(?:[A-Za-z]-?)?(\\d{1,3})\\s*号?登机口|^GATE[_-]?(\\d{1,3})$|^[A-HJ-Z](\\d{1,3})$", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(target);
        if (gateM.find()) {
            String g = gateM.group(1) != null ? gateM.group(1) : (gateM.group(2) != null ? gateM.group(2) : gateM.group(3));
            int num = ((Math.max(1, Integer.parseInt(g)) - 1) % 6) + 1;
            var byGate = properties.getLandmarks().get(String.format("GATE_%02d", num));
            if (byGate != null && byGate.size() == 2) return byGate;
        }
        var entM = java.util.regex.Pattern.compile("(\\d{1,2})\\s*号门|(\\d{1,2})\\s*号出入口|^ENTRANCE[_-]?(\\d{1,2})$", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(target);
        if (entM.find()) {
            String g = entM.group(1) != null ? entM.group(1) : (entM.group(2) != null ? entM.group(2) : entM.group(3));
            int num = ((Math.max(1, Integer.parseInt(g)) - 1) % 3) + 1;
            var byEnt = properties.getLandmarks().get(String.format("ENTRANCE_%02d", num));
            if (byEnt != null && byEnt.size() == 2) return byEnt;
        }
        return null;
    }

    private Map<String, Object> navigation(Map<String, Object> input) {
        String target = required(input, "targetLocation");
        String preference = String.valueOf(input.getOrDefault("routePreference", "SHORTEST"));
        if (!Set.of("SHORTEST", "BARRIER_FREE").contains(preference)) throw new IllegalArgumentException("routePreference取值非法");
        int seed = target.hashCode() & 0x7fffffff;
        return Map.of("routeGenerated", true, "estimatedDistance", 25.0 + seed % 476,
                "estimatedDuration", 30 + seed % 571, "waypointCount", 2 + seed % 12);
    }

    private Map<String, Object> escort(Map<String, Object> input) {
        required(input, "targetLocation");
        String mode = required(input, "escortMode");
        if (!Set.of("LEAD", "FOLLOW").contains(mode)) throw new IllegalArgumentException("escortMode必须为LEAD/FOLLOW");
        int duration = range(input, "maxDuration", 60, 1800);
        return Map.of("arrivalStatus", "ARRIVED", "actualDistance", 85.2, "actualDuration", Math.min(420, duration));
    }

    private Map<String, Object> notification(Map<String, Object> input) {
        String type = required(input, "notificationType");
        if (!Set.of("VOICE", "TEXT", "BOTH").contains(type)) throw new IllegalArgumentException("notificationType取值非法");
        required(input, "notificationContent");
        int repeats = range(input, "repeatCount", 1, 5);
        return Map.of("notificationStatus", "SUCCESS", "actualRepeatCount", repeats);
    }

    private Map<String, Object> display(Map<String, Object> input) {
        String type = required(input, "contentType");
        if (!Set.of("TEXT", "IMAGE", "VIDEO", "HTML").contains(type)) throw new IllegalArgumentException("contentType取值非法");
        required(input, "contentData");
        int duration = range(input, "displayDuration", 5, 300);
        return Map.of("displayStatus", "SUCCESS", "actualDuration", duration, "errorMessage", "");
    }

    private String required(Map<String, Object> input, String field) {
        Object value = input.get(field);
        if (value == null || value.toString().isBlank()) throw new IllegalArgumentException(field + "不能为空");
        return value.toString();
    }
    private int range(Map<String, Object> input, String field, int min, int max) {
        Object value = input.get(field);
        if (!(value instanceof Number n) || n.doubleValue() != n.intValue() || n.intValue() < min || n.intValue() > max)
            throw new IllegalArgumentException(field + "范围必须为" + min + "~" + max);
        return n.intValue();
    }
}
