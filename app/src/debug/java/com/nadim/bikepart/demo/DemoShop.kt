package com.nadim.bikepart.demo

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nadim.bikepart.BuildConfig
import com.nadim.bikepart.CartDraft
import com.nadim.bikepart.R
import com.nadim.bikepart.SalesReadSession
import com.nadim.bikepart.ShopError
import com.nadim.bikepart.shop.*
import com.nadim.bikepart.sync.ShopMembership
import com.nadim.bikepart.sync.ShopPermission
import com.nadim.bikepart.sync.ShopRole
import com.nadim.bikepart.ui.Screen
import java.io.File
import kotlinx.coroutines.*
import timber.log.Timber

/** A fresh, unregistered database per visit. Rotation retains it but process recreation cannot reopen it. */
internal class DemoModel(private val app: Application) : AndroidViewModel(app) {
    var demo by mutableStateOf<DemoShop?>(null)
        private set
    var opening by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var visit: Job? = null

    fun open(admin: Boolean) {
        if (opening || demo != null) return
        check(BuildConfig.BUILD_TYPE == "debug" && app.packageName == "com.nadim.bikepart.debug")
        opening = true
        failed = false
        visit = viewModelScope.launch {
            var owned: File? = null
            try {
                val file = File.createTempFile("demo-", ".db", app.noBackupFilesDir)
                owned = file
                Shop.open(app, file.absolutePath, primarySharedRuntime = false).use { local ->
                    local.addDummyData()
                    coroutineScope {
                        demo = DemoShop(local, local.snapshot(), this, app.getString(R.string.could_not_save_try_again), admin)
                        opening = false
                        Timber.d("step=demo_open outcome=ready")
                        awaitCancellation()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Timber.w("step=demo_open outcome=failed reason=local_storage")
                failed = true
                opening = false
                demo = null
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    owned?.let { SQLiteDatabase.deleteDatabase(it) }
                }
            }
        }
    }

    fun exit() {
        demo = null
        visit?.cancel()
    }
}

/** Staff is a display fixture for local routes only. No authenticated session or remote actor is created. */
internal class DemoShop(
    private val local: Shop,
    initial: ShopSnapshot,
    private val scope: CoroutineScope,
    private val saveFailure: String,
    val admin: Boolean,
) {
    val staff by lazy {
        check(!admin)
        ShopMembership("demo-staff", ShopRole.Staff, setOf(ShopPermission.ReadSales, ShopPermission.Checkout))
    }
    val sales by lazy { SalesReadSession(local, staff) }
    var snapshot by mutableStateOf(initial)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<ShopError?>(null)
    var draft by mutableStateOf<CartDraft?>(null)
        private set
    var receipt by mutableStateOf<Sale?>(null)
        private set
    var productId by mutableStateOf("")
    var health: StockHealth? = null
    var query = ""
    var stockSession = 0
    private val stack = mutableStateListOf<Screen>(Screen.Home)
    val screen get() = stack.last()
    val navigationStack: List<Screen> get() = stack
    private var autosave: Job? = null

    fun tab(target: Screen) {
        Snapshot.withMutableSnapshot {
            stack.clear()
            stack.add(target)
        }
        error = null
    }

    var form by mutableStateOf(SampleFields(null))
        private set

    fun go(target: Screen) {
        if (admin && (target == Screen.Create || target == Screen.Edit)) {
            val item = if (target == Screen.Edit) snapshot.products.single { it.id == productId } else null
            form = SampleFields(item, item != null && hasImage(item.id))
        }
        stack.add(target)
        error = null
    }

    fun back() {
        if (busy) return
        if (screen == Screen.Cart && draft?.dirty == true) {
            save { backAfterSave() }
        } else backAfterSave()
    }

    private fun backAfterSave() {
        error = null
        if (stack.size > 1) stack.removeAt(stack.lastIndex) else tab(Screen.Home)
    }

    fun stock(filter: StockHealth?, search: String = "") {
        health = filter
        query = search
        stockSession++
        tab(Screen.Stock)
    }

    /** Only one structural change at a time. Keep UI validation failures on the current screen. */
    private fun runLocal(block: suspend Shop.() -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                local.block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: SimilarProduct) {
                error = ShopError(failure.message ?: saveFailure, similar = true)
            } catch (failure: ShopValidation) {
                error = ShopError(failure.message ?: saveFailure, failure.field, definitionId = failure.definitionId)
            } catch (failure: IllegalArgumentException) {
                error = ShopError(failure.message ?: saveFailure)
            } catch (_: Exception) {
                Timber.w("step=demo_action outcome=failed reason=local_storage")
                error = ShopError(saveFailure)
            } finally {
                busy = false
            }
        }
    }

    /** Only the Admin workspace can dispatch catalog and stock writes to this visit's local handle. */
    fun change(done: () -> Unit = {}, write: suspend Shop.() -> Unit) {
        check(admin)
        runLocal {
            write()
            snapshot = local.snapshot()
            done()
        }
    }

    // Preview only. No photo references, files or sync operations are created.
    private val images = mutableSetOf<String>()
    fun hasImage(id: String) = id in images

    fun saved(id: String) {
        if (form.image) images.add(id) else images.remove(id)
        showProduct(id)
    }

    fun showProduct(id: String) {
        productId = id
        tab(Screen.Home)
        go(Screen.Detail)
    }

    fun openCart(id: String) {
        draft = CartDraft(snapshot.carts.single { it.id == id })
        go(Screen.Cart)
    }

    fun newCart() = runLocal {
        val id = createCart()
        snapshot = local.snapshot()
        tab(Screen.Carts)
        openCart(id)
    }

    fun delete(versions: Map<String, Long>) = runLocal {
        versions.forEach { (id, version) -> discardCart(id, version) }
        snapshot = local.snapshot()
        tab(Screen.Carts)
    }

    fun edit(next: CartDraft) {
        draft = next.copy(dirty = true)
        error = null
        autosave?.cancel()
        autosave = scope.launch {
            delay(450)
            save()
        }
    }

    fun step(id: String, delta: Int) {
        val current = draft ?: return
        val quantity = current.quantities[id]?.toLongOrNull() ?: return
        if (quantity <= 0 || (delta != -1 && delta != 1)) return
        if (delta > 0 && snapshot.products.find { it.id == id }?.canIncreaseDraftQuantity(quantity) != true) return
        edit(current.copy(quantities = current.quantities + (id to (quantity + delta).toString())))
    }

    /** Keep whole-line removal on the same transient demo autosave path. */
    fun removeCartProduct(id: String) {
        val current = draft ?: return
        if ((current.quantities[id]?.toLongOrNull() ?: 0L) <= 0) return
        edit(current.copy(quantities = current.quantities + (id to "0")))
    }

    fun reload() {
        val id = draft?.cart?.id ?: return
        autosave?.cancel()
        draft = CartDraft(snapshot.carts.single { it.id == id })
        error = null
    }

    /** Preserve edits received while Room saves and flush the last version before leaving the editor. */
    fun save(done: () -> Unit = {}) = runLocal {
        while (true) {
            val pending = draft ?: return@runLocal
            if (!pending.dirty) break
            val cart = pending.cart
            saveCart(cart.id, cart.editVersion, pending.customer, pending.quantities, customerPhone = pending.phone)
            snapshot = local.snapshot()
            val saved = snapshot.carts.single { it.id == cart.id }
            draft = if (draft === pending) CartDraft(saved) else draft?.copy(cart = saved)
        }
        done()
    }

    fun add(product: String, quantity: String) = runLocal {
        val cart = requireNotNull(draft).cart
        addCartProduct(cart.id, cart.editVersion, product, quantity)
        snapshot = local.snapshot()
        draft = CartDraft(snapshot.carts.single { it.id == cart.id })
        backAfterSave()
    }

    fun complete(cart: Cart, cash: String) = runLocal {
        receipt = checkoutNew(cart.id, cart.editVersion, cash)
        snapshot = local.snapshot()
        draft = null
        tab(Screen.Carts)
        go(Screen.Receipt)
    }

    fun showReceipt(cartId: String) = runLocal {
        receipt = local.receipt(cartId)
        go(Screen.Receipt)
    }

    fun appearance(mode: Appearance) = runLocal {
        setAppearance(mode)
        snapshot = local.snapshot()
    }
}
