"""把用户提供的菜品图片导入到项目。

用法：
    python scripts/import_dish_images.py 图片目录

规则：
    - 文件名用「菜品名」或「菜品ID」，扩展名 jpg/jpeg/png/webp
      例：现磨豆浆.jpg、麻辣烫.png、DI0000000000000000000000000004.jpg
    - 复制到 backend/uploads/dishes 和 uploads/dishes
    - dish.image 更新为 /api/static/dishes/<dishId>.<ext>
    - 清 Redis 菜品详情缓存
"""
import os
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MYSQL = r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe"
REDIS = r"D:\SE\redis-5.0.14.1\redis-cli.exe"
UPLOAD_DIRS = [
    os.path.join(ROOT, "backend", "uploads", "dishes"),
    os.path.join(ROOT, "uploads", "dishes"),
    os.path.join(ROOT, "backend", "src", "main", "resources", "dish-images"),
]
ENV = dict(os.environ)
ENV.setdefault("MYSQL_PWD", os.environ.get("DB_PASSWORD", ""))
EXTS = {".jpg", ".jpeg", ".png", ".webp"}


def dishes():
    sql = "SELECT id, dish_name FROM dish WHERE deleted=0;"
    raw = subprocess.check_output(
        [MYSQL, "-u", "root", "--default-character-set=utf8mb4", "-N", "-B",
         "-D", "campus_ai_delivery", "-e", sql], env=ENV)
    by_id, by_name = {}, {}
    for line in raw.decode("utf-8").splitlines():
        parts = line.split("\t")
        if len(parts) >= 2:
            by_id[parts[0]] = parts[1]
            by_name[parts[1]] = parts[0]
    return by_id, by_name


def main():
    if len(sys.argv) < 2:
        print("用法: python scripts/import_dish_images.py <图片目录>")
        return
    src_dir = sys.argv[1]
    by_id, by_name = dishes()
    for d in UPLOAD_DIRS:
        os.makedirs(d, exist_ok=True)
    imported, unmatched = 0, []
    for name in sorted(os.listdir(src_dir)):
        path = os.path.join(src_dir, name)
        if not os.path.isfile(path):
            continue
        stem, ext = os.path.splitext(name)
        if ext.lower() not in EXTS:
            continue
        dish_id = stem if stem in by_id else by_name.get(stem)
        if not dish_id:
            unmatched.append(name)
            continue
        ext = ".jpg" if ext.lower() == ".jpeg" else ext.lower()
        for d in UPLOAD_DIRS:
            shutil.copyfile(path, os.path.join(d, dish_id + ext))
        url = "/api/static/dishes/" + dish_id + ext
        subprocess.run(
            [MYSQL, "-u", "root", "--default-character-set=utf8mb4",
             "-D", "campus_ai_delivery", "-e",
             f"UPDATE dish SET image='{url}' WHERE id='{dish_id}';"],
            env=ENV, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        imported += 1
        print(f"OK {name} -> {by_id[dish_id]} ({dish_id})")
    if os.path.exists(REDIS):
        subprocess.run([REDIS, "flushdb"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    # 同步图片路径 SQL，方便队友拉代码后执行
    resource_dir = UPLOAD_DIRS[2]
    lines = ["-- 菜品图片路径同步（2026-12-15）",
             "-- 图片随源码位于 backend/src/main/resources/dish-images/，",
             "-- 队友拉代码后执行本脚本即可；重复执行无副作用。",
             "USE campus_ai_delivery;", ""]
    for file_name in sorted(os.listdir(resource_dir)):
        stem, _ = os.path.splitext(file_name)
        lines.append(f"UPDATE dish SET image='/api/static/dishes/{file_name}' WHERE id='{stem}';")
    with open(os.path.join(ROOT, "database", "upgrade-2026-12-15-dish-images.sql"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print(f"imported={imported}, unmatched={unmatched}")


if __name__ == "__main__":
    main()
