package com.libseat.repository;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.model.*;
import org.springframework.context.ApplicationContext;
import java.util.function.Consumer;

/** Explicit database fixture writes; no managed entities or automatic dirty checking. */
public class FixtureRows {
 private final ApplicationContext context;
 public FixtureRows(ApplicationContext context) { this.context=context; }
 @SuppressWarnings("unchecked") private <T> BaseMapper<T> mapper(Class<?> type) {
  Class<?> mapper=switch(type.getSimpleName()) {
   case "UserRow" -> UserMapper.class;
   case "LibraryRow" -> LibraryMapper.class;
   case "SeatRow" -> SeatMapper.class;
   case "ReservationRow" -> ReservationMapper.class;
   case "WaitlistRow" -> WaitlistMapper.class;
   case "WaitlistEventRow" -> WaitlistEventMapper.class;
   case "EmailTokenRow" -> EmailTokenMapper.class;
   case "SystemRulesRow" -> SystemRulesMapper.class;
   case "UserChangeRequestRow" -> UserChangeRequestMapper.class;
   case "NotificationRow" -> NotificationMapper.class;
   case "AuditLogRow" -> AuditLogMapper.class;
   default -> throw new IllegalArgumentException(type.getName());
  };
  return (BaseMapper<T>)context.getBean(mapper);
 }
 private Object id(Object row) {try {return row.getClass().getMethod("getId").invoke(row);}catch(ReflectiveOperationException e){throw new IllegalArgumentException(e);}}
 public <T> T insert(T row) {BaseMapper<T> m=mapper(row.getClass());m.insert(row);return m.selectById((java.io.Serializable)id(row));}
 public <T> void update(T row) {if(mapper(row.getClass()).updateById(row)!=1)throw new IllegalStateException("fixture update failed");}
 public <T> void change(Class<T> type,Object id,Consumer<T> change) {BaseMapper<T> m=mapper(type);T row=m.selectById((java.io.Serializable)id);change.accept(row);update(row);}
 public void delete(Object row) {mapper(row.getClass()).deleteById((java.io.Serializable)id(row));}
}
