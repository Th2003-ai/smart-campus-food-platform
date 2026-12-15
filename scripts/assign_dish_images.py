"""给食堂菜品配真实图片：按 cfn_class 从 ChineseFoodNet 训练集取图。

- 图片复制到 backend/uploads/dishes/<dishId>.jpg
- dish.image 更新为 /api/static/dishes/<dishId>.jpg
- 没有 cfn_class 的菜保持 SVG 封面（特殊菜可手工映射）
"""
import glob
import os
import shutil
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MYSQL = r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe"
DATASET = r"D:\chinesefoodnet\cache\train"
UPLOAD_DIR = os.path.join(ROOT, "backend", "uploads", "dishes")
# IDEA 从项目根目录启动时 ./uploads 指向 ROOT/uploads，因此两处都放一份
UPLOAD_DIR_BOTH = [UPLOAD_DIR, os.path.join(ROOT, "uploads", "dishes")]

# 208 类之外的展示菜：借用相近类别的实拍图
SPECIAL = {"麻辣烫": "193", "现磨豆浆": "188"}

ENV = dict(os.environ)
ENV.setdefault("MYSQL_PWD", os.environ.get("DB_PASSWORD", ""))


def query():
    sql = ("SELECT id, dish_name, IFNULL(cfn_class,'') FROM dish "
           "WHERE deleted=0 ORDER BY shop_id, id;")
    raw = subprocess.check_output(
        [MYSQL, "-u", "root", "--default-character-set=utf8mb4", "-N", "-B",
         "-D", "campus_ai_delivery", "-e", sql],
        env=ENV)
    rows = []
    for line in raw.decode("utf-8").splitlines():
        parts = line.split("\t")
        if len(parts) >= 3:
            rows.append((parts[0], parts[1], parts[2]))
    return rows


def main():
    os.makedirs(UPLOAD_DIR, exist_ok=True)
    rows = query()
    used = {}
    copied = 0
    for dish_id, name, cfn in rows:
        cls = cfn if cfn else SPECIAL.get(name)
        if not cls:
            continue
        images = sorted(glob.glob(os.path.join(DATASET, cls, "*.jpg"))
                        + glob.glob(os.path.join(DATASET, cls, "*.jpeg")))
        if not images:
            print("SKIP no image:", cls, name)
            continue
        index = used.get(cls, 0)
        used[cls] = index + 1
        src = images[index % len(images)]
        ext = os.path.splitext(src)[1].lower()
        if ext == ".jpeg":
            ext = ".jpg"
        dst = os.path.join(UPLOAD_DIR, dish_id + ext)
        shutil.copyfile(src, dst)
        for extra in UPLOAD_DIR_BOTH[1:]:
            os.makedirs(extra, exist_ok=True)
            shutil.copyfile(src, os.path.join(extra, dish_id + ext))
        url = "/api/static/dishes/" + dish_id + ext
        subprocess.run(
            [MYSQL, "-u", "root", "--default-character-set=utf8mb4",
             "-D", "campus_ai_delivery", "-e",
             f"UPDATE dish SET image='{url}' WHERE id='{dish_id}';"],
            env=ENV, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        copied += 1
    print(f"copied={copied}, classes={len(used)}")


if __name__ == "__main__":
    main()
