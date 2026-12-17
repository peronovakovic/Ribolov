package ba.ribolov.posts.internal;

import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import jakarta.persistence.EntityNotFoundException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;

/** Posts through the runtime account and its row policies. */
@SpringBootTest(properties = {
        "spring.datasource.url=${IT_DATABASE_URL}", "spring.datasource.username=${IT_DATABASE_USERNAME}",
        "spring.datasource.password=${IT_DATABASE_PASSWORD}", "spring.flyway.enabled=true",
        "spring.flyway.url=${IT_DATABASE_URL}", "spring.flyway.user=${IT_MIGRATION_USERNAME}",
        "spring.flyway.password=${IT_MIGRATION_PASSWORD}", "spring.jpa.hibernate.ddl-auto=validate",
        "ribolov.database.identity-context=true", "ribolov.media.directory=target/it-media"
})
@ActiveProfiles("test")
class PostgresPostsIT {
    private static final String ISSUER = "https://identity.example.test";
    private static final byte[] PNG = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=");
    private static final byte[] MP4 = {0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 2, 0, 'i', 's', 'o', 'm'};
    private static final Path MEDIA = Path.of("target/it-media");
    @Autowired PostBoard board;
    @Autowired DataSource runtime;
    private Connection owner;
    private final List<UUID> users = new ArrayList<>(), organizations = new ArrayList<>();
    private UUID author, other, adminA, adminB, a, b, closed;
    private String tag;

    record Bytes(byte[] content) implements PostBoard.Upload {
        public long size() { return content.length; }
        public InputStream open() { return new ByteArrayInputStream(content); }
    }

    @BeforeEach
    void fixtures() throws Exception {
        owner = DriverManager.getConnection(System.getenv("IT_DATABASE_URL"), System.getenv("IT_MIGRATION_USERNAME"), System.getenv("IT_MIGRATION_PASSWORD"));
        tag = UUID.randomUUID().toString().substring(0, 8);
        author = user("Autor " + tag); other = user("Drugi");
        UUID adminUserA = user("Admin A"), adminUserB = user("Admin B");
        a = organization("Post A " + tag, "ACTIVE"); b = organization("Post B " + tag, "ACTIVE"); closed = organization("Post C " + tag, "ARCHIVED");
        adminA = role(adminUserA, a); adminB = role(adminUserB, b);
    }

    @AfterEach
    void cleanup() throws Exception {
        if (owner == null) return;
        try {
            for (UUID id : organizations) {
                execute("DELETE FROM posts.post_like WHERE post_id IN (SELECT id FROM posts.post WHERE organization_id = ?)", id);
                execute("DELETE FROM posts.post_comment WHERE post_id IN (SELECT id FROM posts.post WHERE organization_id = ?)", id);
                execute("DELETE FROM posts.post_media WHERE post_id IN (SELECT id FROM posts.post WHERE organization_id = ?)", id);
                execute("DELETE FROM posts.post WHERE organization_id = ?", id);
            }
            for (UUID id : users) execute("DELETE FROM access.account_photo WHERE user_id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.role_assignment WHERE user_id = ?", id);
            for (UUID id : organizations) execute("DELETE FROM organizations.organization WHERE id = ?", id);
            for (UUID id : users) execute("DELETE FROM access.application_user WHERE id = ?", id);
        } finally { owner.close(); users.clear(); organizations.clear(); }
    }

    @Test
    void anyUserPublishesAPostMarkedWithAnAssociationAndItsSiteShowsIt() throws Exception {
        long filesBefore = files();
        // Without an association, or with one that is not active, nothing is published and no file stays behind.
        assertThatThrownBy(() -> board.publish(caller(author), null, "Ulov", List.of(new Bytes(PNG))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("udruženje");
        assertThatThrownBy(() -> board.publish(caller(author), closed, "Ulov", List.of(new Bytes(PNG))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> board.publish(caller(author), UUID.randomUUID(), "Ulov", List.of(new Bytes(PNG))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> board.publish(caller(author), a, "  ", List.of(new Bytes(PNG)))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> board.publish(caller(author), a, "Ulov", List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> board.publish(caller(author), a, "Ulov", List.of(new Bytes("<svg/>".getBytes()))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(files()).isEqualTo(filesBefore);

        // A photo and a video with a description.
        var post = board.publish(caller(author), a, " Šaran od 8 kg ", List.of(new Bytes(PNG), new Bytes(MP4)));
        assertThat(post.description()).isEqualTo("Šaran od 8 kg");
        assertThat(post.associationName()).isEqualTo("Post A " + tag);
        assertThat(post.authorName()).isEqualTo("Autor " + tag);
        assertThat(post.media()).extracting(PostBoard.Media::kind).containsExactly("IMAGE", "VIDEO");
        assertThat(post.media()).extracting(PostBoard.Media::contentType).containsExactly("image/png", "video/mp4");
        assertThat(files()).isEqualTo(filesBefore + 2);

        // The author is shown with their profile photo; every active user's photo is public, a deactivated one's is not.
        execute("INSERT INTO access.account_photo(user_id,content_type,content,updated_at) VALUES (?,'image/png',?,CURRENT_TIMESTAMP)", author, PNG);
        execute("INSERT INTO access.account_photo(user_id,content_type,content,updated_at) VALUES (?,'image/png',?,CURRENT_TIMESTAMP)", other, PNG);
        assertThat(board.posts(caller(other), a, null, false)).singleElement().satisfies(view -> assertThat(view.authorPhotoUpdatedAt()).isNotNull());
        assertThat(board.authorPhoto(caller(other), post.id())).hasValueSatisfying(photo -> assertThat(photo.content()).isEqualTo(PNG));
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            mode(connection, author, true, false);
            assertThat(rows(connection, "SELECT count(*) FROM access.account_photo WHERE user_id IN ('" + author + "','" + other + "')")).isEqualTo(2);
            connection.rollback();
            execute("UPDATE access.application_user SET active = false WHERE id = ?", other);
            mode(connection, author, true, false);
            assertThat(rows(connection, "SELECT count(*) FROM access.account_photo WHERE user_id IN ('" + author + "','" + other + "')")).isOne();
            connection.rollback();
            execute("UPDATE access.application_user SET active = true WHERE id = ?", other);
        }

        // The site of A shows it to everyone, marking the author's own; the site of B does not.
        assertThat(board.posts(caller(author), a, null, false)).singleElement().satisfies(view -> assertThat(view.own()).isTrue());
        assertThat(board.posts(caller(other), a, null, false)).singleElement().satisfies(view -> assertThat(view.own()).isFalse());
        assertThat(board.posts(caller(other), b, null, false)).isEmpty();
        // The home page shows the posts of every association; a page continues with the earlier ones.
        var second = board.publish(caller(other), b, "Na drugoj vodi", List.of(new Bytes(PNG)));
        var home = board.posts(caller(author), null, null, false).stream().filter(view -> Set.of(post.id(), second.id()).contains(view.id())).toList();
        assertThat(home).extracting(PostBoard.PostView::id).containsExactly(second.id(), post.id());
        assertThat(home).extracting(PostBoard.PostView::own).containsExactly(false, true);
        assertThat(board.posts(caller(author), null, second.createdAt(), false)).extracting(PostBoard.PostView::id)
                .contains(post.id()).doesNotContain(second.id());
        // The profile shows only the user's own posts.
        assertThat(board.posts(caller(other), null, null, true)).extracting(PostBoard.PostView::id).containsExactly(second.id());
        assertThat(board.posts(caller(author), null, null, true)).extracting(PostBoard.PostView::id).containsExactly(post.id());
        assertThat(board.posts(new PortalAccounts.Caller(ISSUER, UUID.randomUUID().toString(), null, false, null), null, null, true)).isEmpty();
        var file = board.media(caller(other), post.id(), post.media().get(1).id());
        assertThat(file.contentType()).isEqualTo("video/mp4");
        assertThat(Files.readAllBytes(file.path())).isEqualTo(MP4);

        // A user who signed in without a local account publishes too, and gets an account with no role.
        UUID fresh = UUID.randomUUID();
        var guest = new PortalAccounts.Caller(ISSUER, fresh.toString(), null, false, "Gost " + tag);
        var guestPost = board.publish(guest, b, "Prvi post", List.of(new Bytes(PNG)));
        users.add((UUID) value("SELECT id FROM access.application_user WHERE subject = '" + fresh + "'"));
        assertThat(guestPost.authorName()).isEqualTo("Gost " + tag);
        assertThat(rows("SELECT count(*) FROM access.role_assignment r JOIN access.application_user u ON u.id = r.user_id WHERE u.subject = '" + fresh + "'")).isZero();
    }

    @Test
    void usersLikeAndCommentOnShownPosts() throws Exception {
        var post = board.publish(caller(author), a, "Ulov", List.of(new Bytes(PNG)));
        // A like is given once and taken back; everyone sees how many there are and whether they gave one.
        assertThat(board.like(caller(other), post.id(), true)).isEqualTo(new PostBoard.Reaction(1, true));
        assertThat(board.like(caller(other), post.id(), true)).isEqualTo(new PostBoard.Reaction(1, true));
        assertThat(board.like(caller(author), post.id(), true)).isEqualTo(new PostBoard.Reaction(2, true));
        assertThat(board.posts(caller(other), a, null, false)).singleElement().satisfies(view -> {
            assertThat(view.likes()).isEqualTo(2); assertThat(view.liked()).isTrue(); });
        // Everyone sees who likes it, the latest first; a user who only likes has a public profile without posts.
        assertThat(board.likers(caller(other), post.id())).extracting(PostBoard.LikerView::id, PostBoard.LikerView::own)
                .containsExactly(tuple(author, false), tuple(other, true));
        assertThat(board.likers(caller(other), post.id())).allSatisfy(liker -> assertThat(liker.name()).isNotBlank());
        assertThat(board.author(caller(author), other).posts()).isZero();
        assertThat(board.like(caller(other), post.id(), false)).isEqualTo(new PostBoard.Reaction(1, false));
        assertThat(board.posts(caller(other), a, null, false).getFirst().liked()).isFalse();

        // Comments, oldest first; the author of each removes their own, the administrator of the association any.
        var first = board.comment(caller(other), post.id(), new PostBoard.NewComment(" Lijep primjerak! "));
        assertThat(first.text()).isEqualTo("Lijep primjerak!");
        var second = board.comment(caller(author), post.id(), new PostBoard.NewComment("Hvala"));
        assertThatThrownBy(() -> board.comment(caller(other), post.id(), new PostBoard.NewComment(" "))).isInstanceOf(IllegalArgumentException.class);
        assertThat(board.comments(caller(other), post.id())).extracting(PostBoard.CommentView::text, PostBoard.CommentView::own)
                .containsExactly(tuple("Lijep primjerak!", true), tuple("Hvala", false));
        assertThat(board.posts(caller(other), a, null, false).getFirst().comments()).isEqualTo(2);
        assertThatThrownBy(() -> board.removeOwnComment(caller(author), post.id(), first.id())).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> board.removeCommentAsAdministrator(staff(adminB), adminB, post.id(), first.id())).isInstanceOf(EntityNotFoundException.class);
        board.removeOwnComment(caller(other), post.id(), first.id());
        board.removeCommentAsAdministrator(staff(adminA), adminA, post.id(), second.id());
        assertThat(board.comments(caller(other), post.id())).isEmpty();
        assertThat(rows("SELECT count(*) FROM posts.post_comment WHERE post_id = '" + post.id() + "' AND removed_at IS NOT NULL")).isEqualTo(2);

        // The public profile of the author: their name and their shown posts; a user with nothing shown has none.
        assertThat(board.author(caller(other), author)).satisfies(profile -> {
            assertThat(profile.name()).isEqualTo(post.authorName()); assertThat(profile.posts()).isEqualTo(1); });
        assertThat(board.posts(caller(other), null, author, null, false)).extracting(PostBoard.PostView::id).containsExactly(post.id());
        assertThat(board.posts(caller(other), null, other, null, false)).isEmpty();
        assertThat(board.author(caller(author), other)).satisfies(profile -> {
            assertThat(profile.name()).isEqualTo("Drugi"); assertThat(profile.posts()).isZero(); });
        // A search finds a shown user by part of the name, without case or diacritics; a blank search finds nobody.
        String part = post.authorName().substring(0, Math.min(3, post.authorName().length())).toUpperCase(java.util.Locale.ROOT);
        assertThat(board.searchAuthors(caller(other), part)).extracting(PostBoard.AuthorView::id).contains(author);
        assertThat(board.searchAuthors(caller(other), " ")).isEmpty();
        assertThat(PostBoard.fold("Šarić Đurić")).isEqualTo("saric djuric");

        // A removed post takes no likes or comments.
        board.removeOwn(caller(author), post.id());
        // A user without posts still has a public profile; a deactivated one has none and is found by nobody.
        assertThat(board.author(caller(other), author).posts()).isZero();
        execute("UPDATE access.application_user SET active = false WHERE id = ?", other);
        assertThatThrownBy(() -> board.author(caller(author), other)).isInstanceOf(EntityNotFoundException.class);
        assertThat(board.searchAuthors(caller(author), "drugi")).extracting(PostBoard.AuthorView::id).doesNotContain(other);
        execute("UPDATE access.application_user SET active = true WHERE id = ?", other);
        assertThat(board.searchAuthors(caller(author), "DRUGI")).extracting(PostBoard.AuthorView::id).contains(other);
        assertThatThrownBy(() -> board.like(caller(other), post.id(), true)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> board.comment(caller(other), post.id(), new PostBoard.NewComment("Kasno"))).isInstanceOf(EntityNotFoundException.class);

        // Row policies: a like or comment is not written as someone else.
        var shown = board.publish(caller(author), a, "Drugi", List.of(new Bytes(PNG)));
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            mode(connection, other, false, true);
            try (var q = connection.prepareStatement("INSERT INTO posts.post_like(id,post_id,user_id,created_at) VALUES (?,?,?,CURRENT_TIMESTAMP)")) {
                q.setObject(1, UUID.randomUUID()); q.setObject(2, shown.id()); q.setObject(3, author);
                assertThatThrownBy(q::executeUpdate).isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
            }
            connection.rollback();
            mode(connection, other, false, true);
            try (var q = connection.prepareStatement("INSERT INTO posts.post_comment(id,post_id,author_id,author_name,text,created_at) VALUES (?,?,?,'X','Y',CURRENT_TIMESTAMP)")) {
                q.setObject(1, UUID.randomUUID()); q.setObject(2, shown.id()); q.setObject(3, author);
                assertThatThrownBy(q::executeUpdate).isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
            }
            connection.rollback();
        }
    }

    @Test
    void theAuthorOrTheAdministratorOfTheMarkedAssociationRemovesAPost() throws Exception {
        var mine = board.publish(caller(author), a, "Moj post", List.of(new Bytes(PNG)));
        var second = board.publish(caller(author), a, "Drugi post", List.of(new Bytes(PNG)));
        // Another user and the administrator of another association cannot remove it.
        assertThatThrownBy(() -> board.removeOwn(caller(other), mine.id())).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> board.removeAsAdministrator(staff(adminB), adminB, mine.id(), new PostBoard.Removal("Ne")))
                .isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> board.removeAsAdministrator(staff(adminA), adminA, second.id(), new PostBoard.Removal(" ")))
                .isInstanceOf(IllegalArgumentException.class);

        board.removeOwn(caller(author), mine.id());
        assertThatThrownBy(() -> board.removeOwn(caller(author), mine.id())).isInstanceOf(IllegalStateException.class);
        board.removeAsAdministrator(staff(adminA), adminA, second.id(), new PostBoard.Removal("Nije u vezi s ribolovom."));
        assertThat(board.posts(caller(other), a, null, false)).isEmpty();
        assertThat(board.posts(caller(other), null, null, false)).extracting(PostBoard.PostView::id).doesNotContain(mine.id(), second.id());
        assertThatThrownBy(() -> board.media(caller(other), mine.id(), mine.media().getFirst().id())).isInstanceOf(EntityNotFoundException.class);
        assertThat(rows("SELECT count(*) FROM posts.post WHERE id = '" + second.id() + "' AND NOT removed_by_author AND removed_by_id = '" + adminA
                + "' AND removal_reason = 'Nije u vezi s ribolovom.'")).isOne();
    }

    @Test
    void rowPoliciesKeepPostsToTheSiteTheAuthorAndTheAdministrator() throws Exception {
        var post = board.publish(caller(author), a, "Post", List.of(new Bytes(PNG)));
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            // Without a mode nothing is visible; the site and the author see it.
            mode(connection, author, false, false);
            assertThat(rows(connection, "SELECT count(*) FROM posts.post WHERE id = '" + post.id() + "'")).isZero();
            connection.rollback();
            mode(connection, other, true, false);
            assertThat(rows(connection, "SELECT count(*) FROM posts.post_media m JOIN posts.post p ON p.id = m.post_id WHERE p.id = '" + post.id() + "'")).isOne();
            // A post is not written as someone else, nor while reading the site.
            assertThatThrownBy(() -> insertPost(connection, author)).isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
            connection.rollback();
            mode(connection, other, false, true);
            assertThatThrownBy(() -> insertPost(connection, author)).isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
            connection.rollback();
            // A post without a photo or video is refused when the transaction commits.
            mode(connection, other, false, true);
            insertPost(connection, other);
            assertThatThrownBy(connection::commit).isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("23514"));
            connection.rollback();
            // The author cannot delete it, nor change its description.
            mode(connection, author, false, true);
            try (var q = connection.createStatement()) {
                assertThatThrownBy(() -> q.executeUpdate("DELETE FROM posts.post WHERE id = '" + post.id() + "'")).isInstanceOf(SQLException.class);
            }
            connection.rollback();
            try (var q = connection.createStatement()) {
                mode(connection, author, false, true);
                assertThatThrownBy(() -> q.executeUpdate("UPDATE posts.post SET description = 'x' WHERE id = '" + post.id() + "'")).isInstanceOf(SQLException.class);
            }
            connection.rollback();
        }
    }

    private void insertPost(Connection connection, UUID as) throws SQLException {
        try (var q = connection.prepareStatement("INSERT INTO posts.post(id,author_id,author_name,organization_id,description,created_at)"
                + " VALUES (?,?,'X',?,'Opis',CURRENT_TIMESTAMP)")) {
            q.setObject(1, UUID.randomUUID()); q.setObject(2, as); q.setObject(3, a); q.executeUpdate();
        }
    }
    private void mode(Connection c, UUID user, boolean site, boolean own) throws SQLException {
        try (var q = c.prepareStatement("SELECT set_config('ribolov.issuer', ?, true), set_config('ribolov.subject', ?, true),"
                + " set_config('ribolov.site_reader', ?, true), set_config('ribolov.own_account', ?, true)")) {
            q.setString(1, ISSUER); q.setString(2, user.toString()); q.setString(3, site ? "on" : ""); q.setString(4, own ? "on" : ""); q.execute();
        }
    }
    private long files() throws Exception {
        if (!Files.isDirectory(MEDIA)) return 0;
        try (var list = Files.list(MEDIA)) { return list.count(); }
    }
    private PortalAccounts.Caller caller(UUID user) { return new PortalAccounts.Caller(ISSUER, user.toString(), null, false, null); }
    private OperationalAccess.Caller staff(UUID assignment) throws SQLException {
        return new OperationalAccess.Caller(ISSUER, value("SELECT u.subject FROM access.application_user u JOIN access.role_assignment r ON r.user_id = u.id WHERE r.id = '" + assignment + "'").toString());
    }
    private UUID user(String name) throws SQLException {
        UUID id = UUID.randomUUID(); users.add(id);
        execute("INSERT INTO access.application_user(id,issuer,subject,display_name,active) VALUES (?,?,?,?,true)", id, ISSUER, id.toString(), name);
        return id;
    }
    private UUID organization(String name, String status) throws SQLException {
        UUID id = UUID.randomUUID(); organizations.add(id);
        execute("INSERT INTO organizations.organization(id,name,type,status) VALUES (?,?,'ASSOCIATION',?)", id, name, status); return id;
    }
    private UUID role(UUID user, UUID organization) throws SQLException {
        UUID id = UUID.randomUUID();
        execute("INSERT INTO access.role_assignment(id,user_id,organization_id,role,valid_from) VALUES (?,?,?,'ASSOCIATION_ADMIN',CURRENT_TIMESTAMP - interval '400 days')",
                id, user, organization);
        return id;
    }
    private void execute(String sql, Object... values) throws SQLException {
        try (var q = owner.prepareStatement(sql)) { for (int i = 0; i < values.length; i++) q.setObject(i + 1, values[i]); q.executeUpdate(); }
    }
    private Object value(String sql) throws SQLException {
        try (var q = owner.createStatement(); var r = q.executeQuery(sql)) { r.next(); return r.getObject(1); }
    }
    private int rows(String sql) throws SQLException { return rows(owner, sql); }
    private int rows(Connection c, String sql) throws SQLException {
        try (var q = c.createStatement(); var r = q.executeQuery(sql)) { r.next(); return r.getInt(1); }
    }
}
