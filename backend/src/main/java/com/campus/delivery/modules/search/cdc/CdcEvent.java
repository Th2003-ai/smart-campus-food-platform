package com.campus.delivery.modules.search.cdc;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** binlog 变更事件（只保留回表需要的字段） */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CdcEvent {

    /** dish / shop / knowledge_base */
    private String table;

    /** c=insert u=update d=delete r=snapshot read */
    private String op;

    /** 业务主键 */
    private String id;
}
