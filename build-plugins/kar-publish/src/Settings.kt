package karpublish

import org.jetbrains.amper.plugins.Configurable
import java.nio.file.Path

@Configurable
interface KarPublishSettings {
    /**
     * The Maven repository that `./kotlin do publishKarToRepository` uploads to.
     */
    val repository: RemoteRepository?
}

/**
 * Has the same shape as an entry of the `repositories` list in `module.yaml`, which plugins can't read yet.
 */
@Configurable
interface RemoteRepository {
    /**
     * The URL of the repository, for example `https://maven.example.com/releases`.
     */
    val url: String

    /**
     * Credentials for the repository. Leave this out if it accepts anonymous uploads.
     */
    val credentials: RepositoryCredentials?
}

@Configurable
interface RepositoryCredentials {
    /**
     * A `.properties` file that holds the credentials.
     */
    val file: Path

    /**
     * The key in [file] that holds the username.
     */
    val usernameKey: String

    /**
     * The key in [file] that holds the password.
     */
    val passwordKey: String
}
