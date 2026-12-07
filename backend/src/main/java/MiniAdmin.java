import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

public class MiniAdmin {
    private static final String TASKS = "/api/tasks";
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final Set<String> FRONTEND_ORIGINS = Set.of("http://127.0.0.1:8000", "http://localhost:8000");
    private static final Set<String> STATUSES = Set.of("todo", "doing", "done");
    private final String database;

    private record Task(long id, String title, String status) {}

    private static class RequestError extends RuntimeException {
        final int status;

        RequestError(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private MiniAdmin(String path) throws SQLException {
        database = "jdbc:sqlite:" + path;
        try (var connection = DriverManager.getConnection(database);
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS tasks (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        title TEXT NOT NULL,
                        status TEXT NOT NULL CHECK (status IN ('todo', 'doing', 'done'))
                    )
                    """);
        }
    }

    public static void main(String[] args) throws IOException, SQLException {
        int port = 8080;
        String path = "backend/tasks.db";
        for (int i = 0; i < args.length; i += 2) {
            if (i + 1 == args.length) throw new IllegalArgumentException("启动参数缺少值");
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[i + 1]);
                case "--db" -> path = args[i + 1];
                default -> throw new IllegalArgumentException("未知启动参数 " + args[i]);
            }
        }
        var app = new MiniAdmin(path);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", app::handle);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        System.out.println("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                String host = exchange.getRequestHeaders().getFirst("Host");
                if (host == null || !host.matches("(?i)(localhost|127\\.0\\.0\\.1)(:[0-9]+)?")) {
                    throw new RequestError(403, "请使用本机地址访问");
                }
                String origin = exchange.getRequestHeaders().getFirst("Origin");
                exchange.getResponseHeaders().set("Vary", "Origin");
                if (origin != null) {
                    if (!FRONTEND_ORIGINS.contains(origin)) throw new RequestError(403, "此来源无权访问");
                    exchange.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
                }
                handleApi(exchange, exchange.getRequestURI().getPath());
            } catch (RequestError error) {
                sendJson(exchange, error.status, Map.of("error", error.getMessage()));
            } catch (SQLException error) {
                System.err.println(error);
                sendJson(exchange, 500, Map.of("error", "数据库操作失败，请重试"));
            }
        }
    }

    private void handleApi(HttpExchange exchange, String path) throws IOException, SQLException {
        String method = exchange.getRequestMethod();
        boolean collection = path.equals(TASKS);
        if (!collection && !path.matches(TASKS + "/[1-9][0-9]*")) {
            throw new RequestError(404, "接口不存在");
        }
        if (method.equals("OPTIONS")) {
            var headers = exchange.getResponseHeaders();
            headers.set("Access-Control-Allow-Methods", collection ? "GET, POST" : "PUT, DELETE");
            headers.set("Access-Control-Allow-Headers", "Content-Type");
            exchange.sendResponseHeaders(204, -1);
            return;
        }
        if (collection) {
            switch (method) {
                case "GET" -> sendJson(exchange, 200, listTasks());
                case "POST" -> sendJson(exchange, 201, saveTask(exchange, null));
                default -> methodNotAllowed(exchange, "GET, POST, OPTIONS");
            }
            return;
        }

        long id;
        try {
            id = Long.parseLong(path.substring(TASKS.length() + 1));
        } catch (NumberFormatException error) {
            throw new RequestError(404, "任务不存在");
        }
        switch (method) {
            case "PUT" -> sendJson(exchange, 200, saveTask(exchange, id));
            case "DELETE" -> {
                deleteTask(id);
                exchange.sendResponseHeaders(204, -1);
            }
            default -> methodNotAllowed(exchange, "PUT, DELETE, OPTIONS");
        }
    }

    private static void methodNotAllowed(HttpExchange exchange, String methods) {
        exchange.getResponseHeaders().set("Allow", methods);
        throw new RequestError(405, "不支持此请求方法");
    }

    private ArrayList<Task> listTasks() throws SQLException {
        var tasks = new ArrayList<Task>();
        try (var connection = DriverManager.getConnection(database);
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT id, title, status FROM tasks ORDER BY id DESC")) {
            while (rows.next()) tasks.add(task(rows));
        }
        return tasks;
    }

    private Task saveTask(HttpExchange exchange, Long id) throws IOException, SQLException {
        JsonObject data = readJson(exchange);
        String title = text(data, "title").strip();
        String status = text(data, "status");
        if (title.isEmpty() || title.length() > 100 || !StandardCharsets.UTF_8.newEncoder().canEncode(title)) {
            throw new RequestError(400, "任务名称必须为 1 到 100 个字符");
        }
        if (!STATUSES.contains(status)) throw new RequestError(400, "任务状态无效");

        String sql = id == null
                ? "INSERT INTO tasks (title, status) VALUES (?, ?) RETURNING id, title, status"
                : "UPDATE tasks SET title = ?, status = ? WHERE id = ? RETURNING id, title, status";
        try (var connection = DriverManager.getConnection(database);
             var statement = connection.prepareStatement(sql)) {
            statement.setString(1, title);
            statement.setString(2, status);
            if (id != null) statement.setLong(3, id);
            try (var rows = statement.executeQuery()) {
                if (rows.next()) return task(rows);
            }
        }
        throw new RequestError(404, "任务不存在");
    }

    private void deleteTask(long id) throws SQLException {
        try (var connection = DriverManager.getConnection(database);
             var statement = connection.prepareStatement("DELETE FROM tasks WHERE id = ?")) {
            statement.setLong(1, id);
            if (statement.executeUpdate() == 0) throw new RequestError(404, "任务不存在");
        }
    }

    private static Task task(ResultSet rows) throws SQLException {
        return new Task(rows.getLong("id"), rows.getString("title"), rows.getString("status"));
    }

    private static JsonObject readJson(HttpExchange exchange) throws IOException {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            throw new RequestError(415, "请提交 JSON");
        }
        byte[] body = exchange.getRequestBody().readNBytes(4097);
        if (body.length > 4096) throw new RequestError(413, "请求内容过长");
        try {
            var data = JSON.fromJson(new String(body, StandardCharsets.UTF_8), JsonObject.class);
            if (data != null) return data;
        } catch (JsonParseException ignored) {
            throw new RequestError(400, "JSON 格式无效");
        }
        throw new RequestError(400, "JSON 格式无效");
    }

    private static String text(JsonObject data, String name) {
        var value = data.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString()
                : "";
    }

    private static void sendJson(HttpExchange exchange, int status, Object data) throws IOException {
        byte[] bytes = JSON.toJson(data).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
