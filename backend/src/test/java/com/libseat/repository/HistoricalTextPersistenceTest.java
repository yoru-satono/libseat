package com.libseat.repository;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.common.*;
import com.libseat.entity.*;

import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import static org.assertj.core.api.Assertions.assertThat;

class HistoricalTextPersistenceTest extends RepositoryTestBase {
    @Autowired FixtureRows fixtures;
    @Autowired DataSource dataSource;

    @Autowired UserMapper users;
    @Autowired NotificationMapper notifications;

    @Test void templatesRoundTripThroughPostgresAndReadInAnotherLanguage() {
        var user = new UserRow(); String id = UUID.randomUUID().toString();
        user.setUserNo(id.substring(0,20)); user.setEmail(id+"@example.com"); user.setRealName("Reader"); user.setPasswordHash("hash");
        user = fixtures.insert(user);
        var n = new NotificationRow(); n.setUserId(user.getId()); n.setType(NotificationType.ACCOUNT_LOCKED);
        NotificationText.prepare(n, user, 5, 30); fixtures.insert(n); var key=n.getId();
        var loaded=notifications.findById(key).orElseThrow();
        assertThat(loaded.getTemplateArgs()).containsEntry("minutes", "30");
        Messages.withLocale(Locale.US, () -> assertThat(NotificationText.render(loaded.getTemplateId(),loaded.getTemplateArgs(),loaded.getTitle(),loaded.getContent())[1]).contains("30").isNotEqualTo(loaded.getContent()));
    }
    @Test void migrationPreservesLegacyRowsAndCanRunTwice() throws Exception {
        try(var conn=dataSource.getConnection();var statement=conn.createStatement()) {
            statement.execute("create temporary table notifications (title text, content text)");
            statement.execute("create temporary table reservations (cancel_reason text)");
            try {
                statement.execute("insert into notifications values ('old title','old body')");
                statement.execute("insert into reservations values ('original user text')");
                var script=new ClassPathResource("db/migrations/20261202_i18n_read_time.sql");
                ScriptUtils.executeSqlScript(conn,script); ScriptUtils.executeSqlScript(conn,script);
                try(var rows=statement.executeQuery("select content,template_id,template_args from pg_temp.notifications")) {
                    assertThat(rows.next()).isTrue(); assertThat(rows.getString(1)).isEqualTo("old body"); assertThat(rows.getString(2)).isNull();
                }
                try(var rows=statement.executeQuery("select cancel_reason,cancel_reason_type from pg_temp.reservations")) {
                    assertThat(rows.next()).isTrue(); assertThat(rows.getString(1)).isEqualTo("original user text"); assertThat(rows.getString(2)).isNull();
                }
            } finally { statement.execute("drop table pg_temp.notifications,pg_temp.reservations"); }
        }
    }
}
