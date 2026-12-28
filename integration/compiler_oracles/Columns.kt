package boundary

import kotlin.reflect.KClass

class Sentinel
private class Item
private class Internal {
    class Entry
}

annotation class TypeKey(val type: KClass<*>)
annotation class Column(val keys: Array<TypeKey>)
annotation class Columns(val value: Array<Column> = [
    Column([TypeKey(Array<Item>::class), TypeKey(Array<Array<Internal.Entry>>::class)]),
])

@Columns([Column([TypeKey(IntArray::class), TypeKey(Array<Internal.Entry>::class)])])
class Custom

@Columns
class Preset
