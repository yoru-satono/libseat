package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalyticsDiagnostics.Stage.*;
import java.lang.reflect.*;
import java.sql.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/** Same wrapper instance is used as the Spring transaction resource and by JdbcTemplate. */
final class OnlineAnalyticsDataSource extends DelegatingDataSource {
    OnlineAnalyticsDataSource(DataSource target){super(target);}
    @Override public Connection getConnection()throws SQLException{return acquire(()->super.getConnection());}
    @Override public Connection getConnection(String user,String password)throws SQLException{return acquire(()->super.getConnection(user,password));}
    interface Borrow {Connection get()throws SQLException;}
    private Connection acquire(Borrow borrow)throws SQLException {
        var scope=OnlineAnalyticsDiagnostics.current();if(scope==null)return borrow.get();
        long started=System.nanoTime();Throwable failure=null;
        try{
            var connection=borrow.get();long held=System.nanoTime();var closed=new AtomicBoolean();
            return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
                if(method.getName().equals("close") && method.getParameterCount()==0){
                    if(!closed.compareAndSet(false,true))return null;
                    Throwable error=null;try{return invoke(connection,method,args);}catch(Throwable e){error=e;throw e;}finally{scope.record(HOLD,held,error);}
                }
                if(method.getName().equals("equals"))return proxy==args[0];if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
                if(method.getName().equals("toString"))return "ObservedOnlineAnalyticsConnection";
                if(method.getName().equals("unwrap") && ((Class<?>)args[0]).isInstance(proxy))return proxy;
                if(method.getName().equals("isWrapperFor") && ((Class<?>)args[0]).isInstance(proxy))return true;
                Object value=invoke(connection,method,args);
                if(value instanceof Statement statement && (method.getName().equals("createStatement") || method.getName().equals("prepareStatement") || method.getName().equals("prepareCall")))return statement(statement,scope,(Connection)proxy);
                return value;
            });
        }catch(SQLException | RuntimeException e){failure=e;scope.acquireFailure=e;scope.hikariAcquire=getTargetDataSource() instanceof com.zaxxer.hikari.HikariDataSource;throw e;}
        finally{scope.record(ACQUIRE,started,failure);}
    }
    private static Statement statement(Statement target,OnlineAnalyticsDiagnostics.Scope scope,Connection connection){
        Class<?> type=target instanceof CallableStatement?CallableStatement.class:target instanceof PreparedStatement?PreparedStatement.class:Statement.class;
        return (Statement)Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{type},(proxy,method,args)->{
            if(method.getName().equals("equals"))return proxy==args[0];if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
            if(method.getName().equals("toString"))return "ObservedOnlineAnalyticsStatement";
            if(method.getName().equals("getConnection"))return connection;
            if(method.getName().equals("unwrap") && ((Class<?>)args[0]).isInstance(proxy))return proxy;
            if(method.getName().equals("isWrapperFor") && ((Class<?>)args[0]).isInstance(proxy))return true;
            if(!method.getName().startsWith("execute"))return invoke(target,method,args);
            long started=System.nanoTime();Throwable failure=null;
            try{return invoke(target,method,args);}catch(Throwable e){failure=e;throw e;}finally{scope.record(SQL,started,failure);}
        });
    }
    private static Object invoke(Object target,Method method,Object[] args)throws Throwable {
        try{return method.invoke(target,args);}catch(InvocationTargetException e){throw e.getCause();}
    }
}
