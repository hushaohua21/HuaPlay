package com.ecarx.dim_interaction.bussiness.bean

import android.os.Binder
import android.os.IBinder
import android.os.IInterface

// Local Binder fixtures for both CS11 service shapes. These classes are test-only.
class Turn {
    var turnState = 0
    var arrow2 = 0
    var streetName3 = ""
    var distanceToNextGuidance9 = ""
    var distance5 = ""
    var timeEstimated7 = ""
}

interface INavigationDI : IInterface {
    fun turnByTurn(value: Turn)
    class Stub {
        companion object {
            @JvmStatic fun asInterface(binder: IBinder) = binder as INavigationDI
        }
    }
}

interface IAdapterDI : IInterface {
    fun getINavigationDI(): INavigationDI
    class Stub {
        companion object {
            @JvmStatic fun asInterface(binder: IBinder) = binder as IAdapterDI
        }
    }
}

class Navigation : Binder(), INavigationDI {
    val messages = mutableListOf<Turn>()
    var fail = false
    init { attachInterface(this, INavigationDI::class.java.name) }
    override fun asBinder() = this
    override fun turnByTurn(value: Turn) {
        check(!fail)
        messages += value
    }
}

class Adapter(private val nav: Navigation) : Binder(), IAdapterDI {
    init { attachInterface(this, IAdapterDI::class.java.name) }
    override fun asBinder() = this
    override fun getINavigationDI() = nav
}
