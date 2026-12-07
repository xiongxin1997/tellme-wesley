# tellme-wesley
试玩仓库

## 任务管理后台

支持新增、编辑、删除任务，按标题搜索和按状态筛选。

- `frontend/` 是原生 HTML、CSS 和 JavaScript 页面，入口为 `index.html`。
- `backend/` 是 Java 和 SQLite 接口，数据保存在 `backend/tasks.db`。

### 启动后端

需要 JDK 21 和 Maven。在项目根目录运行以下命令。

```bash
mvn -f backend/pom.xml package
java -jar backend/target/mini-admin.jar
```

本机也可用 `/opt/idea/plugins/maven-plugin/lib/maven3/bin/mvn` 执行构建。接口监听 `127.0.0.1:8080`。

### 启动前端

在另一个终端进入项目根目录，用 JDK 自带的静态服务器启动页面。

```bash
jwebserver -b 127.0.0.1 -p 8000 -d "$PWD/frontend"
```

打开 [任务管理后台](http://127.0.0.1:8000/)。页面通过 `http://127.0.0.1:8080/api/tasks` 访问任务接口。
