package com.libseat.persistence;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;

/** Only call with server-defined column names and explicitly chosen changed fields. */
public final class WriteSupport {
 private WriteSupport() {}
 public static <T> void update(BaseMapper<T> mapper,String key,Object id,Object... fields) {
  if(fields.length==0)return;
  if(fields.length%2!=0)throw new IllegalArgumentException("column/value pairs required");
  var update=new UpdateWrapper<T>().eq(key,id);
  for(int i=0;i<fields.length;i+=2)update.set((String)fields[i],fields[i+1]);
  if(mapper.update(null,update)!=1)throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
 }
}
