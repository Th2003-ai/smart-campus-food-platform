FROM docker.elastic.co/elasticsearch/elasticsearch:8.11.1
# IK 分词器必须与 ES 版本严格一致；索引字段使用 ik_max_word / ik_smart
RUN bin/elasticsearch-plugin install --batch \
    https://release.infinilabs.com/analysis-ik/stable/elasticsearch-analysis-ik-8.11.1.zip
