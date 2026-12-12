package whisp.chat.ui.app

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.UUID

/**
 * A [ViewModelStoreOwner] for one stretch of UI, such as the sign-in screen or one
 * account's signed-in graph. Its view models survive configuration changes like
 * the activity's do, but are cleared once the content leaves composition, so the
 * next sign-in or sign-out starts from fresh view models instead of reusing the
 * previous session's.
 */
@Composable
fun rememberScopedViewModelStoreOwner(key: Any): ViewModelStoreOwner {
    val parent = checkNotNull(LocalViewModelStoreOwner.current) {
        "A scoped view model store needs a parent ViewModelStoreOwner; host this content in a ComponentActivity."
    }
    val stores = viewModel(viewModelStoreOwner = parent) { ScopedViewModelStores() }
    val activity = LocalActivity.current
    // Saved with the activity, so a recreated activity finds the same store, while a
    // new composition of the same [key] (signing back in) gets a new one.
    val scope = rememberSaveable(key) { UUID.randomUUID().toString() }
    val owner = remember(stores, scope) {
        val store = stores.storeFor(scope)
        object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = store
        }
    }
    DisposableEffect(stores, scope) {
        onDispose {
            if (activity?.isChangingConfigurations != true) stores.clear(scope)
        }
    }
    return owner
}

/** Holds each scope's store in the parent owner; cleared with it as a last resort. */
internal class ScopedViewModelStores : ViewModel() {
    private val stores = mutableMapOf<String, ViewModelStore>()

    fun storeFor(scope: String): ViewModelStore = stores.getOrPut(scope) { ViewModelStore() }

    fun clear(scope: String) {
        stores.remove(scope)?.clear()
    }

    override fun onCleared() {
        stores.values.forEach(ViewModelStore::clear)
        stores.clear()
    }
}
