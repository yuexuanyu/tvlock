# 电视答题锁 · 远程看护服务端
# 纯标准库，没有任何 pip 依赖 —— 所以镜像很小、构建很快、离线也能构建。
# 基础镜像可以用构建参数换掉。国内直连 Docker Hub 经常超时，
# 所以 .env 里默认指向了一个可用的镜像加速地址（见 .env 注释）。
ARG PY_IMAGE=python:3.12-slim
FROM ${PY_IMAGE}

WORKDIR /app

# 只有一个源文件，没有 requirements.txt
COPY remote_server.py /app/remote_server.py

# 2.1.10：容器入口改成 supervisor.py —— 它守护 remote_server.py。
# 有了它，`/admin/self-update` 推新代码后能以退出码 75 退出、由 supervisor 拉起；
# 新代码起不来时 supervisor 自动回滚到 remote_server.py.bak，不会把服务弄挂。
COPY supervisor.py /app/supervisor.py

# 数据目录（sqlite）。必须挂卷，否则 docker compose down 会把账号和绑定关系一起删掉。
RUN mkdir -p /data
VOLUME ["/data"]

ENV PYTHONUNBUFFERED=1 \
    TZ=Asia/Shanghai

EXPOSE 8099

# 容器自己不做 HTTPS —— 对外加密交给隧道或反代（见 README-部署.md 第 4 节）
# 入口是 supervisor，参数原样透传给 remote_server.py
CMD ["python3", "/app/supervisor.py", "--host", "0.0.0.0", "--port", "8099", "--db", "/data/tvlock.db"]
