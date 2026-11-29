package asia.nana7mi.arirang.hook.gms

import android.os.Parcel
import android.os.Parcelable

internal fun Parcel.matchesInterfaceToken(expected: String): Boolean {
    val oldPosition = dataPosition()
    return try {
        setDataPosition(0)
        enforceInterface(expected)
        true
    } catch (_: Throwable) {
        false
    } finally {
        setDataPosition(oldPosition)
    }
}

internal fun Parcel.replaceWithStringResult(value: String) {
    setDataSize(0)
    setDataPosition(0)
    writeNoException()
    writeString(value)
}

internal fun <T> Parcel.readParcelableAfterInterfaceToken(
    expectedInterface: String,
    creator: Parcelable.Creator<T>
): T? {
    val oldPosition = dataPosition()
    return try {
        setDataPosition(0)
        enforceInterface(expectedInterface)
        val present = readInt()
        if (present != 0) creator.createFromParcel(this) else null
    } catch (_: Throwable) {
        null
    } finally {
        setDataPosition(oldPosition)
    }
}

internal fun Parcel.writeParcelableCompat(value: Parcelable?, flags: Int) {
    if (value == null) {
        writeInt(0)
    } else {
        writeInt(1)
        value.writeToParcel(this, flags)
    }
}
