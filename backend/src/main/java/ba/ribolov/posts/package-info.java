/**
 * Posts: photos, videos or both with a description, published by any signed-in user and marked with the fishing
 * association they are about, without which they are not published. They are shown on the web site of that association.
 * The author removes their own post, the administrator of the marked association removes posts from its site. The
 * files are kept outside the database, in the media directory.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Postovi",
        allowedDependencies = {"access :: api", "access :: model", "organizations :: model"})
package ba.ribolov.posts;
