"""手机端 OTA 元数据组（Store 方法）开发态真相源。

部署时 tools/build_server.py 会把 @inline-payload 之间的字节原样内联回
server/remote_server.py 的 Store 类里（# @inline:store_apk:begin/end）。
class 壳只是让这些带 4 空格缩进的方法在模块里是合法 Python，运行时不实例化。
方法内 self.conn() 为基类设施，内联回类后自然可见。
"""
class _Store_store_apk_Payload:
# @inline-payload:begin
    def set_app_release(self, channel, vc, vn, url, sha, size):
        with self.lock, self.conn() as c:
            c.execute("INSERT INTO app_release(channel,version_code,version_name,url,sha256,size,updated) "
                      "VALUES(?,?,?,?,?,?,?) ON CONFLICT(channel) DO UPDATE SET "
                      "version_code=excluded.version_code, version_name=excluded.version_name, "
                      "url=excluded.url, sha256=excluded.sha256, size=excluded.size, "
                      "updated=excluded.updated",
                      (channel, vc, vn, url, sha, size, int(time.time())))
        return {"channel": channel, "version_code": vc, "version_name": vn,
                "url": url, "sha256": sha, "size": size}

    def get_app_release(self, channel):
        with self.lock, self.conn() as c:
            row = c.execute("SELECT * FROM app_release WHERE channel=?", (channel,)).fetchone()
        return dict(row) if row else None
# @inline-payload:end
