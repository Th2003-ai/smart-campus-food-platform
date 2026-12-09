package com.campus.delivery.modules.search.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;

/** 客服知识库 ES 文档（由 knowledge_base 表同步） */
@Data
@Document(indexName = "campus_knowledge")
public class KnowledgeDoc {

    @Id
    private String id;

    @Field(type = FieldType.Keyword)
    private String category;

    @Field(type = FieldType.Text)
    private String question;

    @Field(type = FieldType.Text)
    private String answer;

    @Field(type = FieldType.Text)
    private String keywords;

    @Field(type = FieldType.Integer)
    private Integer hitCount;

    @Field(type = FieldType.Integer)
    private Integer status;
}
