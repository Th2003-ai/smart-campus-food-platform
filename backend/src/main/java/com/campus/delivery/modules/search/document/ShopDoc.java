package com.campus.delivery.modules.search.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;

import java.math.BigDecimal;

/** 店铺 ES 文档（由 shop 表同步） */
@Data
@Document(indexName = "campus_shop")
public class ShopDoc {

    @Id
    @Field(type = FieldType.Keyword)
    private String id;

    @Field(type = FieldType.Text, analyzer = "ik_max_word", searchAnalyzer = "ik_smart")
    private String shopName;

    @Field(type = FieldType.Text, analyzer = "ik_max_word", searchAnalyzer = "ik_smart")
    private String description;

    @Field(type = FieldType.Text, analyzer = "ik_max_word", searchAnalyzer = "ik_smart")
    private String address;

    @Field(type = FieldType.Integer)
    private Integer businessStatus;

    @Field(type = FieldType.Integer)
    private Integer banStatus;

    @Field(type = FieldType.Double)
    private BigDecimal score;

    @Field(type = FieldType.Integer)
    private Integer monthlySales;
}
