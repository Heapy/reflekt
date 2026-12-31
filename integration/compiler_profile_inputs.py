"""Source fixtures, compiler inputs and independently specified application responses."""
import binary_arguments
import compiler_profile_history as history
from compiler_mutation.plan import ROOT, TOOLS, file_hash
from compiler_mutation.runner import SampleError


FIXTURES = ROOT / "integration/compiler_oracles"
BINARY_ARGUMENTS = ROOT / "integration/binary-arguments"
BINARY_MEMBERS = ROOT / "integration/binary-members"
FALLBACK = ROOT / "fallback/src/main"
OUTER = ROOT / "integration/app/src/main/kotlin/OuterDefaults.kt"
CATALOG = ROOT / "portable/catalog/src/commonMain/kotlin/Catalog.kt"
ADAPTER = FALLBACK / "kotlin/io/heapy/reflekt/fallback/FullFallback.kt"
SERVICE = FALLBACK / "resources/META-INF/services/io.heapy.reflekt.platform.PlatformFallback"
# Constructor lookup and the primary handle must expose the same declaration.
_CONSTRUCTOR = ("<init><T:INVARIANT:[CharSequence]>[0:VALUE:key:T@read:WARM, "
                "1:VALUE:values:List<T?>=@data:WARM]:Record<T>:PUBLIC/final@new:WARM")
_MEMBER_ROWS = (
    "<get-key>[0:INSTANCE:null:Record<T>]:T:PUBLIC/final",
    "<get-label>[0:INSTANCE:null:Record<T>]:String?:PUBLIC/final@get:WARM",
    "<set-label>[0:INSTANCE:null:Record<T>, 1:VALUE:value:String?@update:WARM]:Unit:PUBLIC/final@set:WARM",
    "batch<R:INVARIANT:[Number]>[0:INSTANCE:null:Record<T>, 1:EXTENSION_RECEIVER:null:String, "
    "2:VALUE:count:R@count:WARM, 3:VALUE:rest:LongArray...]:Pair<String,R?>:PUBLIC/final@batch:WARM",
    "equals[0:INSTANCE:null:Record<T>, 1:VALUE:other:Any?]:Boolean:PUBLIC/open/operator",
    "hashCode[0:INSTANCE:null:Record<T>]:Int:PUBLIC/open",
    "key[0:INSTANCE:null:Record<T>]:T:PUBLIC/final@id:WARM",
    "label[0:INSTANCE:null:Record<T>]:String?:PUBLIC/final",
    "lookup[0:INSTANCE:null:Record<T>, 1:VALUE:position:Int=@index:WARM]:T?:PUBLIC/open@parent:WARM",
    "plus[0:INSTANCE:null:Record<T>, 1:CONTEXT:base:Int@context:WARM, 2:VALUE:value:Int@rhs:WARM]:Int:PUBLIC/final/operator",
    "toString[0:INSTANCE:null:Record<T>]:String:PUBLIC/open",
)
_MEMBER_FIELDS = {
    "type": "Record<T:INVARIANT:[CharSequence]>@record:COLD",
    "bases": "[Parent<T>]",
    "primary": _CONSTRUCTOR,
    "constructors": "[" + _CONSTRUCTOR + "]",
    "members": "[" + ", ".join(_MEMBER_ROWS) + "]",
    "declared": "[batch, key, label, plus]",
    "staticFunctions": "[valueOf[0:VALUE:value:String]:Phase:PUBLIC/final, values[]:Array<Phase>:PUBLIC/final]",
    "staticProperties": "matches target",
}
_MEMBER_CONTRACT = "member.contract|" + "|".join(f"{key}={value}" for key, value in _MEMBER_FIELDS.items())

_SUSPEND_ROWS = [
    f"{phase}.{kind}=[Ticket(text=7), null, Code(number=7), Payload(data=bridge), Payload(data=bridge), "
    f"Ticket(text={prefix}), kotlin.Unit, null]/8"
    for phase in ("now", "later") for kind, prefix in (("pos", "arg"), ("map", "default"))
]


def _array_bounds(component, dimensions):
    bound = "[" * dimensions + f"Ljava.lang.{component};"

    def row(depth):
        array = "[" * depth + bound
        return f"{bound}:{array}:{array}:true"

    return f"[{row(1)}, {row(2)}]"


def stamp_methods():
    restricted = "ok:true/rejected,19/rejected,signed/rejected,2-card/rejected"
    inherited = "ok:true/true,19/7,signed/7,2-card/rejected"
    return "stamps|" + ";".join([restricted] * 2 + [inherited] * 2 + [restricted] * 3)


# Producer, optional unmodified caller, entrypoint, and an independently specified response.
PROFILES = {
    "route-order": ("ScreenLayout", "RouteOrder", "boundary.RouteOrderKt",
                    "routing|7:true:true/4:true:true/5:true:true/2:true:true|"
                    "17:true:true/11:true:true/10:true:true/7:true:true|"
                    "6:true:true/3:true:true/3:true:true/0:true:true|"
                    "[Article, Help, Home]/[Article, Help]/Home/Section<*>/[K]/[Any, Destination<List<K?>>]/"
                    "[Any, Destination<List<String?>>, Section<String>]/[Any, Destination, Section]/[article]/"
                    "[Any, Destination<List<receiver Function2<String,Int,String>>>]/"
                    "[Any, Destination<List<Function2<String,Int,String>>>]/"
                    "[function valueOf, function values]/[property entries]|"
                    "caption:caption:true/rows:row:true/cells:cell:false/plain:null:false/extras:null:false/[plain]/[extras]"),
    "menu-registry": ("Menus", "MenuReader", "boundary.MenuReaderKt", "menu|"
                      "[equals, hashCode, label, open, toString]/[equals, hashCode, open, toString]/[label]/[open]/[label]|"
                      "-/-/[id]/-/[id]|"
                      "[equals, hashCode, id, scan, toString]/[equals, hashCode, scan, toString]/[id]/[]/[]|"
                      "-/[equals, hashCode, read, toString]/-/[read]/-|"
                      "[equals, hashCode, read, text, toString]/[equals, hashCode, read, toString]/[text]/[]/[]|"
                      "-/-/[enabled]/-/[enabled]|"
                      "-/-/[enabled]/[count]/[]|"
                      "-/-/[visible]/[remove]/[]|-/-/[visible]/[]/[]|"
                      "-/[equals, hashCode, toString, visible]/-/[]/[local]|"
                      "-/[equals, hashCode, toString, visible]/[hidden]/[]/[]|"
                      "-/[equals, hashCode, key, toString]/[answer]/[key]/[]|"
                      "-/[equals, hashCode, key, toString]/[]/[]/[]|"
                      "(label)/[(), (label)]|none/[(key), (key,rank)]|none/[]"),
    "chart-labels": ("ChartTables", None, "boundary.ChartLabelsKt", "chart|[]|"
                     "[end=true, scale=LOG, start=true]|[LINEAR, LOG]|[end=true, scale=LOG, start=true]|[LINEAR, LOG]"),
    "lite-parents": ("LiteParents", None, "boundary.LiteParentsKt",
                     "parents|[Named, Tagged]:false|[Tagged, Named, Any]:false|[Base, Named]:true|"
                     "count/true/8/5|count/false/14/6/required|count/true/8/5"),
    "histogram-keys": ("Histogram", None, "boundary.HistogramKt", "histogram|"
                       "[3, 5]|[-0.0, NaN]|[sample, null, other]|[true, true, false, false]|[true, true]|true"),
    "projected-keys": ("ProjectedKeys", None, "boundary.ProjectedKeysKt", "projected.keys|"
                       "[true, true, true, true, true, true]|[true, true, true, true, true, true]"),
    "bill-totals": ("Bills", None, "boundary.BillsKt",
                    "bills|5+7:row:8:9/5+5:AC:2:3/5+5:row:3:4/0+0:row:3:4:bdeacdeabcdeabcde|"
                    "5+7:row:8:9/5+5:AC:2:3/5+5:row:3:4/null+null:row:3:4:bdeacdeabcdeabcde"),
    "shelf-views": ("Shelves", None, "boundary.ShelvesKt",
                    "shelves|[check, code, equals, hashCode, owner, toString];[check];[code];[owner];"
                    "[check, code, equals, hashCode, toString];[code];"
                    "[count, equals, hashCode, kind, title, toString];[count, kind];[title];"
                    "[count, equals, hashCode, toString];[title];[equals, hashCode, item, open, toString]"),
    "stamp-methods": ("Stamps", None, "boundary.StampsKt", stamp_methods()),
    "parcel-rates": ("ParcelRates", None, "boundary.ParcelRatesKt",
                     "parcel|[]|rejected:[]|0/null/null|8/null/3|0/a/1|Price(amount=0)|Price(amount=9)|rejected|LBpcpBcpBepe"
                     "|[]rejected:[L]:[L4]|[]rejected:[L]:[Lzone]"),
    "stock-levels": ("Loads", None, "boundary.LoadsKt",
                     "stock|[2:rejected:rejected:3, 2:rejected:rejected:3]|[write2, read2, write2, read2]"),
    "dispatch-orders": ("Dispatches", None, "boundary.DispatchesKt",
                        "dispatch|[rejected:rejected:van-2-6:null-2-0:van-2-3:pscspcs, "
                        "rejected:rejected:van-2-6:null-2-0:van-2-3:pscspcs, "
                        "box-1-5:null-2-7:office-2-6:null-2-0:office-2-6:sspscspcs, "
                        "box-1-5:null-2-7:van-2-6:null-2-0:van-2-3:sspscspcs]"),
    "depot-routes": ("Depots", None, "boundary.DepotsKt",
                     "depot|[true:warehouse-1:warehouse-2, true:warehouse-1:warehouse-2, "
                     "true:counter-1:counter-2, rejected, rejected, true:vendor-1:vendor-2]|"
                     "[warehouse-1, warehouse-2, warehouse-1, warehouse-2, counter-1, counter-2, vendor-1, vendor-2]"),
    "courier-calls": ("Couriers", None, "boundary.CouriersKt",
                      "couriers|[true:true:[both7, both8]:[rejected, rejected], "
                      "true:true:[back7, back8]:[rejected, rejected]]|[both7, both8, back7, back8]|"
                      "[true:rejected, true:rejected]|candidate:false:true/false|key:false:true/false"),
    "job-index": ("JobIndex", None, "boundary.JobIndexKt",
                  "jobs|{create=fun <init>, all=[fun <init>], commands=[fun run], fields=[val code], "
                  "parents=[type Any, type Work], owners=[Any, Work]}"),
    "market-refresh": ("Shipping", None, "boundary.ShippingKt",
                       "market|replacement|[]|[EAST, WEST]|[[]]|[[EAST]]|true:[EAST, WEST]"),
    "offer-page": ("OfferPage", None, "boundary.OfferPageKt", "offer|[]|true|SMALL:LOW:PAPER:0|true|true"),
    "invoice-defaults": ("Invoice", None, "boundary.InvoiceKt",
                         "invoice|[]|[zone, service]|[zone, service, label]|FAST:EAST:2:[]|true:[zone, service, label]|"
                         "3/4 box,5/0 set,0/0 pcs|3/4 box,5/null set,null/null pcs"),
    "flag-board": ("FlagBoard", None, "boundary.FlagBoardKt", "flags|[false:true:Double[][]:Float[], true:true:Long[][]:Byte[]]"),
    "transfers": ("TransferQueue", None, "boundary.TransferQueueKt",
                  "transfers|[large:Long[]:Byte[][]:true, number:String[]:Integer[][]:true]"),
    "stock": ("Stock", None, "boundary.StockKt", "stock|7:3:[]|0:[weight]|0:[weight, zone]|0:[weight, zone]|"
              "4:5:[weight, zone]|0:[weight, zone, shape]|0:[weight, zone, shape, grade]"),
    "parcel-order": ("Parcels", None, "boundary.ParcelsKt", "parcel|[]|[default, explicit]|EXPRESS:[BOX]|true|[default, explicit]"),
    "hub-upgrade": ("Hubs", None, "boundary.HubsKt",
                    "hubs|true|new:7:true/new:3:true/[road:7:true]|new:7:true/shop:7:true/[new:5:true, new:7:true]"
                    "|new:9:true/batch:2:true/[]"),
    "supplier-types": ("Supply", None, "boundary.SupplyKt",
                       "supply" + "|[batch=ListString, cells=ArrayString, item=String, lookup=String]" * 3),
    "freight": ("Freight", None, "boundary.FreightQueriesKt", "prices|Shipping:null:[]|2:[zone]|[rate]:[zone, range]|3:2:[zone, range]"),
    "manifests": ("Manifests", None, "boundary.ManifestsKt",
                  "manifests|[false, true]:[]|[label]|1:[label, count, shipment]|"
                  "[label, count, shipment, address]|0:[label, count, shipment, address, transfer]"),
    "admissions": ("Admissions", None, "boundary.AdmissionsKt",
                   "admissions|null:[entry]|0:[entry, price, gate]|null:[entry, price, gate, entry]|"
                   "null:null:[entry, price, gate, entry, floor, audience, entry]"),
    "delivery-labels": ("ParcelLabels", None, "boundary.ParcelLabelsKt", "delivery|[]|[OPEN]|0|true|true|false|1|[OPEN]"),
    "portable-choice": ("CurrentCatalog", None, "boundary.CurrentCatalogKt",
                        "choice|[Desk:true:false:true, Parcel:false:true:true]|"
                        "[Parcel:false:true:true, Locker:false:false:true]|2"),
    "shelf": ("Shelf", None, "boundary.ShelfKt",
              "shelf|0:0:[]|0:[key, value]|0:[key, value, item]|0:0:[key, value, item]|0:[key, value, item, spare]"),
    "mixer": ("Mixer", None, "boundary.MixerKt", "mixer|true:false|false:true|false:false|3:5:7|7|true:false:9"),
    "array-bounds": ("Archive", None, "boundary.ArchiveKt",
                     "archive|" + _array_bounds("String", 1) + "|" + _array_bounds("Integer", 2)),
    "transit-labels": ("TransitLabels", None, "boundary.TransitLabelsKt", "transit|[true, true, true, true, true]"),
    "portable-parents": ("PortablePublisher", None, "boundary.AdderReaderKt",
                         "adders|[Any, Number, Serializable, Striped64]|[Any, Number, Serializable, Striped64]"),
    "dispatch-views": ("Parcel", None, "boundary.ParcelKt", "parcel|true|true|rush|rush|rush|rush"),
    "portable-filter": ("PortablePublisher", None, "boundary.StockReaderKt",
                        "stock|[CompanionEntry, Blank]|[Box]|[Jar]|[Note]|[Box]|[Blank, CompanionEntry]"),
    "pickup": ("Pickup", None, "boundary.PickupReaderKt",
               "pickup|Pickup:true:[]|Desk:[route, pickup]|true:[route, pickup]|null:[route, pickup, locker]|true:[route, pickup, locker, extra]"),
    "product": ("Product", None, "boundary.ProductKt", "product|labels|parcel|[]|true"),
    "store-providers": ("StoreProviders", None, "boundary.StoreProvidersKt",
                        "stores|Registry:[]|Main:[west, local]|true:[west, local]|true:[west, local, late]|null:[west, local, late, hidden, disk]"),
    "release-parents": ("CourierReader", None, "boundary.CourierReaderKt",
                        "directory|Courier:[]|true:[region]|[Any, Channel, Source, Transport]:[region, access, origin]|"
                        "ready:true:[region, access, origin, kind]|"
                        "[false:true:false, false:false:true, true:true:false, false:true:false]"),
    "published-types": ("Consignment", None, "boundary.ConsignmentKt",
                        "consignment|0:0:[]|0:[kind, access]:{}:[kind, access]|"
                        "0:[kind, access, region, lot]:[]:[kind, access, region, lot]|"
                        "0:[kind, access, region, lot]:{}:[kind, access, region, lot]"),
    "static-orders": ("StaticOrders", None, "boundary.StaticOrdersKt",
                      "orders|[]:pen:[has, get, sale, item]|[]:pen/null:[has, get, has, coupon, quote]|"
                      "[]:pen/2/3:[ship, has, get, has, has, reserve]|[]:rejected:[]:7:[load, receipt]"),
    "release-marks": ("MarkReader", None, "boundary.MarkReaderKt",
                      "release|alpha:[]|[key]:[read]|[body]:[read, write]|QUERY:[EDIT]"),
    "service-discovery": ("ServiceDiscovery", None, "boundary.ServiceDiscoveryKt",
                          "service|Mail:true:[]|true:[module, base]|[send]:[module, base, capability]|Companion:[module, base, capability, factory]|Inbox:[module, base, capability, factory, channel, instance]"),
    "post-arguments": ("PostArguments", None, "boundary.PostArgumentsKt",
                       "post|[]|one/4/true:[post]|0:[post, gate, seal]|[OPEN]:[GOLD]|two/1/false:[post, gate, seal, post]"),
    "gate-settings": ("Gates", None, "boundary.GatesKt",
                      "gates|[0:[limit], 0:[limit, permit], 0:[limit, permit, mode], "
                      "0:[limit, permit, mode, check], 0:[limit, permit, mode, check]]|"
                      "/gate,line,seat,write3/6:read0/2:|//7:/2:|//8:/2:ticket|//9:/1:door"),
    "station-labels": ("Station", None, "boundary.StationKt",
                       "station|[7:0:[], 1:0:[store], 2:0:[desk, store], 5:0:[desk, room, store], "
                       "3:0:[desk, line, room, store], 4:0:[desk, gate, line, room, store], "
                       "5:0:[desk, gate, line, room, seat, store], 6:0:[desk, gate, line, room, row, seat, store]]"),
    "batch-fields": ("Batch", None, "boundary.BatchKt",
                     "batch|5:0:[]|0:[arrival, shelf]|0:0:6:[arrival, shelf]"),
    "mail-annotations": ("MailAnnotations", None, "boundary.MailAnnotationsKt",
                         "mail|OK:3:[]|[read]:[method, constructor]|[write]:[method, constructor, input]|"
                         "old:[SEND]:[STAR]:[method, constructor, input]"),
    "delivery-draft": ("DeliveryDraft", None, "boundary.DeliveryDraftKt",
                       "draft|[S/SL/SLT/SLTM, -/-L/-LT/B, S/A/-/-M, -/A/-/B]|CS!LTM.LT.S!M.."),
    "revoked-defaults": ("RevokedDefaults", None, "boundary.RevokedDefaultsKt",
                         "revoke|false:true:false|9|rejected|[fee, change]"),
    "ledger-totals": ("LedgerTotals", None, "boundary.LedgerTotalsKt",
                      "ledger|[]|41|42|50|saved:7.0|[3:2, 4:1, 5:0, saved]"),
    "java-bounds": ("MethodBounds", None, "frozen.MethodBoundsKt",
                    "java.bounds|[true:INVARIANT:true:true, true:INVARIANT:true:true]|true|book"),
    "portable-tags": ("PublishedTags", None, "boundary.TagReaderKt",
                      "portable.tags|[Preview, Packed, Enabled]|[Enabled, Preview]|"
                      "[Read, Write]|[Read, Write]|[Read, Inspect]|[Read, Inspect]"),
    "numeric-slots": ("NumericSlots", None, "frozen.NumericSlotsKt", "slots.numbers" + "|rejected" * 16),
    "packet-edges": ("PacketEdges", None, "boundary.PacketEdgesKt",
                     "packet.edges|[Any, Retry, Transport<List<T?>>]|[Any, Retry, Transport]|[Packet]|"
                     "[Any, Packet<Int>, Retry, Transport<List<Int?>>]|"
                     "[Any, Packet, Retry, Transport]|[Accepted, Deferred]|[Accepted, Deferred]"),
    "commands": ("Commands", None, "boundary.CommandsKt", "commands|Command|[START]"),
    "settings": ("Preferences", "SettingsReader", "boundary.SettingsReaderKt",
                 "settings|[label, priority, publish, title]|1:5|desk|desk/new|desk:5"),
    "feature-flags": ("Features", None, "boundary.FeaturesKt",
                      "features|[[edit, view], []]|[]:[WEST]:true|remote:required"),
    "schema-update": ("HeaderReader", None, "boundary.HeaderReaderKt",
                      "headers.schema|queue:3:true|jobs:3:true|batch:9:true"),
    "message-formats": ("Formats", None, "reader.MessageQueriesKt",
                        "message.formats|[(boundary.Packet[], [boundary.Packet[][]])]|"
                        "[(java.lang.String, [int[], java.lang.String[]])]|true"),
    "ticket-sales": ("TicketSales", None, "boundary.TicketSalesKt",
                     "ticket.sales|[]|[open]|7|8|[open, E3, move4, move5]|"
                     "[[]:[]:[open, built], []:[open]:[open, built], []:[]:[open, built], "
                     "[]:[]:[open, built], []:[]:[open, built], []:[open]:[open, built]]"),
    "route-contract": ("RouteContract", None, "boundary.RouteContractKt",
                       "route.contract|replacement|[" + ", ".join(["[[true, true, true, true]]"] * 3) + "]"),
    "live-policy": ("PolicyReader", None, "boundary.PolicyReaderKt",
                    "live.policy|replacement|[]|[DONE, EAST, START, WEST]|[(0, [0])]|"
                    "[([START], [[EAST]]), ([], [[EAST]])]"),
    "job-binding": ("JobBinding", None, "boundary.JobBindingKt", "jobs.routing|11|11|[enqueue, work, enqueue, work]"),
    "catalog-keys": ("Directory", "DirectoryReader", "boundary.DirectoryReaderKt",
                     "catalog.keys|7/7/[]|2/2/[]|2/2/[]|1/1/[]|1/1/[]"),
    "generic-registry": ("Decoders", "DecoderReader", "boundary.DecoderReaderKt",
                         "decoder.registry|[[Source:IN:[CharSequence], Value:OUT:[Number], Key:INVARIANT:[Comparable<Key>]]]|"
                         "[default[][]->Value, keys[][]->List<Key?>, merge[T:INVARIANT:[CharSequence, Comparable<T>]]"
                         "[Key, T?, List<in T>]->Pair<Value,T?>, merge[T:INVARIANT:[Comparable<T>]]"
                         "[List<*>, Array<T?>]->T?, pair[A:INVARIANT:[CharSequence], B:INVARIANT:[Comparable<A>]]"
                         "[A?, B]->Pair<B,A?>, read[][Source]->Value]"),
    "factory-keys": ("FactoryKeys", None, "boundary.FactoryKeysKt", "factory.overloads|sent|a-b|lib|wide:item|ambiguous"),
    "source-keys": ("Returns", "KeyReader", "boundary.KeyReaderKt", "binary.references|[true, true, true]|mail|7|next:ok"),
    "facade-keys": ("Messages", "MessageReader", "boundary.MessageReaderKt",
                    "messages.routes|3|3|[deliver=42, deliver=mail:ready, sendTo=user:ok]"),
    "publish-order": ("PublishOrder", None, "boundary.PublishOrderKt", "publish.order|[]|send-default|send-user|"
                      "key-label|next-label|[file, default, send-default, send-user, class, key, done, key-label, "
                      "body, next-label, body]"),
    "creator-rows": ("CreatorRows", None, "boundary.CreatorQueriesKt", "catalog.builders|"
                     "[default, local, 5, public, ready]|[2, 2, 2]|[PUBLIC, PRIVATE]|[Body, Header]|"
                     "[null, Builder, Builder]|rejected"),
    "static-receiver": ("StaticReceiver", None, "boundary.StaticReceiverKt",
                        "sink.emissions|INPUT|DEFAULT|[input, evaluate, default]"),
    "unindexed-members": ("UnindexedMembers", None, "boundary.UnindexedMembersKt", "account.members|"
                          "[balance, id]|[label]|[debit, debit]|[<init>, <init>]|<init>|[revision]|[published]"),
    "annotation-keys": ("AnnotationKeys", None, "boundary.AnnotationKeysKt", "annotations.keys|"
                        "[first, first, other]|[true, true, true, true, false]|[true, true, true]|true|true|first|true"),
    "command-factory": ("CommandFactory", None, "boundary.CommandFactoryKt",
                        "commands.register|[true, true, true]|[urgent:7, untitled:1, bulk:1, untitled:3]|2"),
    "marker-edges": ("MarkerEdges", None, "boundary.MarkerEdgesKt", "service.members|[revision]|"
                     "[equals, hashCode, serve, toString]|[revision]|[audit, equals, hashCode, serve, toString]|"
                     "[name, revision]|[equals, hashCode, serve, toString]"),
    "detached-rows": ("DetachedRows", None, "boundary.DetachedRowsKt", "catalog.inherited|"
                      "[equals, hashCode, select, toString, version]|[index, items]|[equals, hashCode, open, toString]|"
                      "[close, equals, hashCode, toString]|[id]|[label]|[title]"),
    "access-grants": ("AccessGrants", None, "boundary.AccessGrantsKt", "settings.access|"
                      "[computed:[PUBLIC, PUBLIC, PUBLIC]:---/-G-/PGS/--S/---/--S/PGS/-G-/---, "
                      "hidden:[PRIVATE, PRIVATE, PRIVATE]:---/PGS/PGS/---/---/PGS/PGS/---/---, "
                      "limited:[PUBLIC, PUBLIC, PRIVATE]:---/PGS/PGS/---/---/--S/PGS/---/---, "
                      "stored:[PUBLIC, PUBLIC, PUBLIC]:---/-G-/PGS/---/---/--S/PGS/---/---]|[PUBLIC, PRIVATE]:[]"),
    "intersections": ("Intersections", None, "boundary.IntersectionsKt",
                      "method.intersections|[minus:PUBLIC:-I:4, plus:PUBLIC:--:6, scale:PUBLIC:--:10]"
                      + "|[minus:PUBLIC:OI:4, plus:PUBLIC:OI:6, scale:PUBLIC:--:10]" * 3),
    "suspend-results": ("SuspendResults", None, "boundary.SuspendResultsKt", "suspend.results|" + "|".join(_SUSPEND_ROWS)),
    "member-contract": ("Contract", None, "boundary.ContractKt", _MEMBER_CONTRACT),
    "print-registry": ("PrintDefinitions", "PrintReader", "boundary.PrintReaderKt",
                       "print|[compose, copies, duplicate, queue, unlisted]|[compose, copies]|[[ok]]|[true]|"
                       "[Bundle:false:true:[amount:false], Sheet:true:false:[copies:true]]"),
    "route-registry": ("RouteDefinitions", "RouteReader", "boundary.RouteReaderKt",
                       "routes.registry|[render, render, replace, reset, route, update]|"
                       "[count, display, label, secret, size, title]|[render, reset, update]|[display, secret, title]|"
                       "[display, render, reset, secret, title, update]|[]|[count, label]|[update]|[render]|[label]"),
    "method-parameters": ("MethodParameters", None, "boundary.MethodParametersKt",
                          "method.parameters|[binary=value:1:VALUE:Int:[]:false:[], "
                          "explicit=number:1:VALUE:Int:[written]:false:[], plain=null:1:VALUE:Int:[]:false:[], "
                          "runtime=value:1:VALUE:Int:[present]:false:[], source=null:1:VALUE:Int:[]:false:[]]|"
                          "[count=next:1:VALUE:Int:[named]:false:[], submit=text:1:VALUE:String:[class-value], "
                          "topic=value:1:VALUE:String:[class-value]:true:[class-write]]|"
                          "[count=next:1:VALUE:Int:[named]:false:[], submit=text:1:VALUE:String:[request], "
                          "topic=value:1:VALUE:String:[local]:true:[]]|"
                          "[custom=input:1:VALUE:Int:[]:false:[real], delegated=null:1:VALUE:Int:[delegate]:false:[], "
                          "field=null:1:VALUE:Int:[]:false:[], hidden=null:1:VALUE:Int:[]:false:[], "
                          "restricted=value:1:VALUE:Int:[]:false:[visible]]"),
    "method-owners": ("MethodOwners", "OwnerReader", "boundary.OwnerReaderKt",
                      "method.owners|[InterfaceFirst, ClassFirst, AbstractReceiver, Explicit]|[]|matches target dispatch"),
    "projection-views": ("ProjectionViews", None, "frozen.ProjectionViewsKt",
                         "projection.views|parent|child|relay|replacement|method"),
    "erased-gauges": ("Gauges", None, "boundary.GaugesKt",
                      "gauge|[" + ", ".join(["true:true:byte:3:short:4:byte:5:byte:5"] * 3) + "]"
                      "|true:count/Integer/0,now/Integer/0,count/Integer/2,now/Integer/2"
                      "|true:label/String/0,now/String/0,label/String/1,now/String/1"),
    "text-relays": ("RelayKeys", None, "frozen.RelayKeysKt",
                    "relay|[" + ", ".join(["[s/s, s?/s?, l?s?/l?s?, l?s?/l?s?]:null:true"] * 3) + "]"),
    "kotlin-relays": ("KotlinRelays", None, "frozen.KotlinRelaysKt",
                      "kotlin.relays|String,String?,List<String?>?,List<String?>?,N=null/42|"
                      "String,String?,List<String?>?,List<String?>?,N=null/42|"
                      "String?,String?,List<String?>?,List<String?>?,N=null/42|"
                      "List<String?>,List<String?>?,List<List<String?>?>?,List<String?>?,N=null/42|"
                      "Any?,Any?,List<Any?>?,List<Any?>?,Number=null/42|"
                      "Any,Any?,List<Any?>?,List<Any?>?,Number=null/42"),
    "raw-types": ("RawViews", None, "frozen.RawViewsKt",
                  "raw.views|List<Any?>;Class<Any>;Map<Any?,Any?>;List<*>;List<String>;List<Array<String>>;N=42|"
                  "List<Any?>;Class<Any>;Map<Any?,Any?>;List<*>;List<String>;List<Array<Any>>;N=42|"
                  "List<Any?>;Class<Any>;Map<Any?,Any?>;List<Any?>;List<Any?>;List<Any?>;Number=42|"
                  "List<Any?>;Class<Any>;Map<Any?,Any?>;List<Any?>;List<Any?>;List<Any?>;Number=42"),
    "platform-types": ("PlatformTypes", None, "frozen.PlatformTypesKt",
                       "platform.types|..:.../..,.../...,./.,../..,./.,.../...|..:.../..,.../...,./.,../..,./.,.../..."
                       "|..:..?/.?,..?/..?,?/?,.?/.?,./.,..?/..?|..:..??/.??,..??/..??,??/??,.??/.??,./.,..??/..??"
                       "|INVARIANT|null/7,null/7|8"),
    "java-arrays": ("ArrayViews", None, "frozen.ArrayViewsKt",
                    "array.views|true:true:=:=,=,=,==,==,+=,+,-,=,=,=,+=|true:true:=:=,=,=,==,==,+=,+,-,=,=,=,+="
                    "|true:true:=:=,=,=,==+,==,+=+,++,-+,=+,=+,=+,+=+|true:true:=:=,=,=,==-,==,+=-,+-,--,=-,=-,=-,+=-"
                    "|==,+=|=,==,=="),
    "collection-views": ("CollectionViews", None, "boundary.CollectionViewsKt",
                         "collection.views|[" + ", ".join(["distinct"] * 9) + "]|"
                         "[Iterable<E>, Collection<E?>?, List<E?>, Set<E>, Map<E,E?>, Entry<E,E?>, "
                         "Iterator<E>, ListIterator<E>, List<E?>]|[true, true]|16|[false, true]|[false, true]"),
    "channels": ("Channels", None, "boundary.ChannelsKt",
                 "channels|[Any, Group, Slot]|INVARIANT:false:receiver|INVARIANT:false:plain|"
                 "OUT:true:receiver|OUT:true:receiver"),
    "receiver-types": ("ReceiverTypes", None, "boundary.ReceiverTypesKt",
                       "receiver.types|[receiver, plain]|[ordinary:plain:plain:read-only, renderer:receiver:receiver:receiver]|"
                       "[receiver, receiver]|true|[apply:plain, copy:plain, factory:receiver, nested:plain, table:receiver]|"
                       "[receiver, plain]|[receiver, receiver]|xx"),
    "internal-paths": ("InternalQueries", None, "boundary.InternalQueriesKt",
                       "internal.paths|2|[INTERNAL:7, PUBLIC:row]|[INTERNAL:7, PUBLIC:row]|[local]|"
                       "[INTERNAL:9]|[PUBLIC:12]|[86]|[87]|[92]"),
    "parent-shapes": ("ParentShapes", None, "boundary.ParentShapesKt", "parent.shapes|[LongAdder]|"
                      "[LongAdder, Striped64, Number, Any, Serializable]|"
                      "[BeanContext, BeanContextChild, Any, Collection, Iterable, DesignMode, Visibility]|"
                      "[LongAdder, Striped64, Number, Any, Serializable]"),
    "stored": ("StoredOwner", None, "boundary.StoredQueriesKt",
               "indexed.records|[[cell, equals, hashCode, key, read, secret, toString], [key, secret], [cell], [read]]|"
               "[[accepts, equals, hashCode, label, route, submit, toString], [label], [accepts, submit], [route]]|"
               "[equals, hashCode, toString, value]|0"),
    "dsl-owners": ("DslOwners", None, "boundary.DslOwnersKt",
                   "dsl.owners|7:7:7|1:true|7|[factory, toolkit, toolkit]"),
    "enum-layers": ("EnumLayers", None, "boundary.EnumLayersKt",
                    "enum.layers|[]|[DONE, DRAFT, EAST, WEST]|0|default:0|"
                    "[DONE, DRAFT, EAST, NORMAL, RUSH, WEST]|0"),
    "omissions": ("Omissions", None, "boundary.OmissionsKt", "request.omissions|[M/MP/MPQ, X/XP/XPQ, M/-/-Q, "
                  "X/-/-Q, M/MP/?, X/XP/?, M/-/?, X/-/?]|[MPQPQMQQMPPM]"),
    "class-queries": ("ClassQueries", None, "boundary.ClassQueriesKt",
                      "class.queries|[true, true, [live], true, true, true, true]|[0, 1, 2, 1, 2]|[9, 1, true, true]"),
    "bindings": ("Bindings", None, "boundary.BindingsKt",
                 "bindings.inventory|[[secret, token, visible], [score], [weight], [load, reset], [distance], [run], [item]]"),
    "facts": ("MetadataFacts", None, "boundary.MetadataFactsKt", "metadata.facts|[type]|[Item]|[T]|[Endpoint]|"
              "[[constructor], [action], [argument], [field], [read], [write], [input]]|false|data|true"),
    "hierarchy": ("Hierarchy", None, "boundary.HierarchyKt", "stream.hierarchy|[Any, Left<T>, Right<T>]|"
                  "[Any, Envelope<Int>, Left<Int>, Right<Int>, Stream<List<Int?>>]|"
                  "[Any, Envelope<Int>, Left<Int>, Right<Int>, Stream<List<Int?>>]|"
                  "[Envelope]|[Any, Envelope, Left, Right, Stream]|[Any, Stream]|[Closed, Created]|[Closed, Created, Expired]|true"),
    "ticket-keys": ("Tickets", None, "boundary.TicketsKt", "ticket|[]|[42, 42, 2, 42]|2|45|7"),
    "keys": ("Keys", None, "boundary.KeysKt", "registry.keys|29|29|29|[]|[]"),
    "aliases": ("Aliases", None, "boundary.AliasesKt",
                "routes.alias|left/1|left|left|right|true|no match|no match|no match"),
    "actions": ("Actions", None, "boundary.ActionsKt", "actions.registry|"
                "[accept:PUBLIC:[open], dispatch:PUBLIC:[abstract], emit:INTERNAL:[final, infix], "
                "get:PRIVATE:[final, operator], nativeCall:PUBLIC:[final, external], receive:PROTECTED:[open], "
                "retry:PUBLIC:[final], submit:PUBLIC:[final, inline], waitFor:PUBLIC:[final, suspend]]|"
                "[retry:true:false, id:false:false, id:false:false, priority:true:false, labels:false:true, "
                "start:true:false, limit:true:false, block:false:false]|[route]|"
                "[DEFAULT:true:false, current:false:false, key:false:false, tag:false:true]|[key]"),
    "callbacks": ("Callbacks", None, "boundary.CallbacksKt",
                  "handlers.callbacks|[3, 5, 3, 7, 11]|276|0|0|rejected|20|rejected"),
    "definite": ("Definite", None, "boundary.DefiniteKt", "codec.definite|"
                 "[true, true, false, true, true, true, false, true, true]|1:2:3|"
                 "[true, false, false, true, false, true]|rejected"),
    "wide-signature": ("MatrixQueries", None, "boundary.MatrixQueriesKt", "packet.shape|8|true|true|8:done"),
    "array-roles": ("ArrayRoles", None, "boundary.ArrayRolesKt",
                    "annotation.abi|[]|[COLD, WARM]|0|[Ljava.lang.Class;|true|[name, age]|"
                    "[entries:property:PUBLIC, valueOf:function:PUBLIC, values:function:PUBLIC]|"
                    "[clone:PROTECTED:true, compareTo:PUBLIC:true, name:PUBLIC:true, ordinal:PUBLIC:true, "+
                    "toString:PUBLIC:false]"),
    "generic-key": ("GenericOwner", None, "boundary.GenericOwnerKt", "generic.owner|[T:false]|[T:false]|hello"),
    "reified": ("GenericAccess", None, "boundary.GenericAccessKt",
                "reified.shapes|[token:[true]]|[count:[], token:[true]]|[alias]|1:ok|1:2"),
    "owned": ("Owned", None, "boundary.OwnedKt", "owned.registry|true|orders|ready|offline"),
    "migration": ("Migration", None, "boundary.MigrationKt", "migration.handlers|true|"
                  "[dispatch, equals, hashCode, key, toString]|[key]|true"),
    "module": ("ModuleQueries", None, "boundary.ModuleQueriesKt",
               "module.queries|[[Ljava.lang.String;|[Branch, Factory, Leaf]|[Branch, Leaf]|ambiguous|wide:code"),
    history.NAME: (history.PHASES[0], None, "query.QueryKt", history.NEW),
    history.RETENTION: (history.PHASES[0], None, "query.QueryKt", history.RETAINED),
    history.HEADER: (history.PHASES[0], None, "query.QueryKt", history.HEADER_NEW),
    "java-owners": ("JavaOwners", None, "boundary.JavaOwnersKt",
                    "java.owners|[Any, Callable, Runnable]|[0, 0, 1]|[call, run]|2:2|0"),
    "restricted": ("Restricted", None, "boundary.RestrictedKt",
                   "restricted.shapes|[secret]|[delayed:true, lengthCopy:true, number:true]|true|PRIVATE|"
                   "[boundary.Internal, boundary.Middle, kotlin.Any]"),
    "binary-slots": ("BinarySlots", None, "boundary.SlotQueriesKt", "binary.slots|Hidden|visible|ambiguous"),
    "compound": ("Compound", None, "kotlinx.reflect.lite.foreign.CompoundKt", "report.compound|2|true|OK|empty"),
    "integral-text": ("IntegralText", None, "boundary.IntegralTextKt", "annotation.integrals|"
                      "[@boundary.ByteField(signed=(byte)0x80), @boundary.LongField(signed=-9223372036854775808L)]|"
                      "[@boundary.ByteField(signed=(byte)0x7f), @boundary.LongField(signed=9223372036854775807L)]"),
    "spelling": ("Spelling", None, "boundary.SpellingKt",
                 "annotation.spelling|@boundary.Space(name=\"line\\n\")|@boundary.Symbol(symbol='\\t')|[]|[fresh, fresh, fresh]"),
    "dispatch": ("Dispatch", None, "kotlinx.reflect.lite.DispatchKt", "dispatch.calls|true|1|5|8|true|17|action"),
    "bridges": ("Bridges", None, "boundary.BridgesKt", "method.bridges|[get, nativeFlag, render, scale]|"
                "[CharSequence, Comparable]|[null, 6, two]|[3, 8.0, 5.0]|true:12|6:true"),
    "links": ("Links", None, "boundary.LinksKt", "binary.links|[Any, Library, Marker]|[List<Int>]|"
              "[local, remote]|remote|true:true|9:true:true:false:4|id"),
    "accessors": ("Accessors", None, "boundary.AccessorsKt",
                  "accessors.read|false:open:false|L:false:value:true|2|7|[tag]"),
    "abstract": ("Abstract", None, "boundary.AbstractKt", "class.creation|"
                 "[abstract, denied, abstract, required, denied]|"
                 "[abstract, abstract, abstract, abstract, sealed, abstract fun, final value, "
                 "final inner, open, final companion, final data]"),
    "binary-layout": ("SheetReader", None, "boundary.SheetReaderKt", "binary.layout|[]:[INITIAL, FINAL]|0|"
                      "[ids:[[Ljava.lang.String;]:[INITIAL], amounts:[[[Ljava.lang.Integer;, [I]:[FINAL, INITIAL]]|"
                      "[name, value]|[id]:[ids:[true:[Ljava.lang.Object;]:[]]"),
    "extension-annotations": (
        "ExtensionAnnotations", None, "boundary.ExtensionAnnotationsKt",
        "extension.annotations|[read:String[][][INSTANCE:null=-, CONTEXT:owner=owner:Integer[], "
        "EXTENSION_RECEIVER:null=-, VALUE:path=path:Long[]], write:int[][][][INSTANCE:null=-, CONTEXT:id=id:Short[], "
        "EXTENSION_RECEIVER:null=text:String[], VALUE:state=state:Boolean[][]]]|"
        "reader:Character[][INSTANCE:null=-, CONTEXT:cell=cell:Byte[], EXTENSION_RECEIVER:null=-]|"
        "get:Double[][INSTANCE:null=-, CONTEXT:row=row:Boolean[], EXTENSION_RECEIVER:null=key:int[][]]|"
        "set:Object[][INSTANCE:null=-, CONTEXT:row=row:Boolean[], EXTENSION_RECEIVER:null=key:int[][], VALUE:value=value:Float[]]",
    ),
    "archived-annotations": (
        "ArchivedRoutes", None, "boundary.ArchivedRoutesKt",
        "archive.routes|[ids:Integer[][]/Long[], names:String[]/int[][]]|"
        "[Double:Short[][][]/long[][]:true, Int:String[][]/Double[]:true, Long:Byte[][][]/Float[][]:true, "
        "String:Boolean[][]/Byte[][]:true, Unit:Character[]/Short[][]:true]",
    ),
    "binary-arguments": ("BinaryArguments", None, "boundary.BinaryArgumentsKt",
                         "binary.arguments|" + binary_arguments.expected("ENABLE", binary_arguments.MATCH)),
    "binary-labels": ("ColumnReader", None, "boundary.ColumnReaderKt",
                      "binary.labels|units|[id+key:[Ljava.lang.Integer;, event:[[Ljava.lang.String;]"),
    "column-labels": ("Headers", None, "boundary.HeadersKt",
                      "headers|[id/key=java.lang.Integer[], event=java.lang.String[][]]|[start=long]|"
                      "[input=java.lang.String]|[title=java.lang.String[]]|"
                      "[id/key=java.lang.Integer[], event=java.lang.String[][]]|[write=java.lang.Integer[]]|"
                      "[output=java.lang.Byte[]]|[fetch=int]|[id/key=java.lang.Integer[], event=java.lang.String[][]]"),
    "binary-arrays": ("ArrayDefaults", None, "boundary.ArrayDefaultsKt",
                      "binary.arrays|[Ljava.lang.String;/[[I:[Ljava.lang.String;:"
                      "[[[Ljava.lang.String;/[I, [[I/[Ljava.lang.Integer;]|[[[I"),
    "scope": ("Scoped", None, "boundary.ScopedKt", "scope.prefix|"
              "[Branch, Child, Factory, Holder, Lists, Parent, Selected, Tag, Uses]|[indexed]|[id, required]|true|"
              "[channels, cursor, dictionary, letters, names, stream]"),
    "private-table": ("PrivateOwner", None, "boundary.PrivateQueriesKt",
                      "binary.private-table|[PRIVATE, PUBLIC]|PRIVATE|[Hidden, Nested]|Hidden|[id, secret]|"
                      "[extension]|[shout]|concealed:visible|ambiguous|[[title], [caption], [], [route], [route], []]|ambiguous"),
    "payload": ("Payload", None, "boundary.PayloadKt", "payload.tables|true:true|true:true|"
                "[first=1, middle=2, tail=3]|[false:false, true:true, false:false]"),
    "creation": ("Creation", None, "boundary.CreationKt", "binary.creation|default|rejected|mixed|rejected"),
    "rejections": ("RejectedConstructors", None, "boundary.RejectedConstructorsKt",
                   "binary.rejections|rejected|rejected|rejected|rejected|[]"),
    "defaults": ("Defaults", None, "boundary.DefaultsKt",
                 "annotation.defaults|[]|[COLD, WARM]|Hidden:Hidden|0|INTERNAL|boundary.Row|[COLD, WARM]|WARM|[entries]|"
                 "[]:[MAIL, PICKUP]:MAIL:[MAIL, PICKUP]"),
    "generic": ("Generic", None, "boundary.GenericKt",
                "generic.tokens|[In:IN:CharSequence, Out:OUT:Number, Key:INVARIANT:Comparable]|T:true:true|true:true:IN|"
                "[[Ljava.lang.Comparable;|true|[Out, T]|(7, 3)|[9]|false"),
    "slots": ("Slots", None, "boundary.SlotsKt",
              "context.slots|[null, null, count, prefix]|row/5|$context-String:k|"
              "[INSTANCE, CONTEXT, EXTENSION_RECEIVER, VALUE]|start:end|[null, unit]|[null, unit]|18"),
    "handles": ("Handles", None, "boundary.HandlesKt", "handles.read|test|test|3:10|2|false:false|6:15|15|1:test|1:15"),
    "catalog": ("CatalogQueries", None, "boundary.CatalogQueriesKt",
                "catalog.queries|[Data, UnitTask]|[Data, UnitTask]|true|row|true|boundary.Group.Data|[Data, UnitTask]|true"),
    "enums": ("Enums", None, "boundary.EnumsKt", "enum.operations|PUBLIC|1|OUT|0|true"),
    "foreign": ("ForeignEnum", None, "kotlinx.reflect.lite.foreign.ForeignEnumKt", "enum.foreign|7|true"),
    "outer": ("OuterArguments", None, "boundary.OuterArgumentsKt",
              "outer.defaults|true|Ar1|C?|[r2, B, BC?, D]|AAr1Cr3|[1, 2, 3]"),
    "outer-local": ("OuterLocal", None, "boundary.OuterLocalKt",
                    "outer.local|ABC/local|ABC/local|[[(true, [VALUE])], [(true, [INSTANCE])]]"),
    "exact-lookup": ("ExactLookup", None, "boundary.ExactLookupKt",
                     "selection.exact|23|17|31|duplicate|read|[code, equals, hashCode, lookup, lookup, read, toString]"),
    "selectors": ("Selectors", None, "boundary.SelectorsKt", "selector.name|left|1|[left, right]|no match"),
    "partitions": ("Parts", "PartitionCaller", "boundary.PartitionCallerKt",
                   "index.parts|[First, Last]|97|4656|true"),
    "related": ("Related", None, "boundary.RelatedKt",
                "index.related|[written]|true|[Named, Nested]|Named|[code]|8|4"),
    "masks": ("Masks", None, "boundary.MasksKt", "mask.inherited|31|47|55|38/38|33"),
    "classes": ("Library", "Consumer", "boundary.ConsumerKt", "binary.descendants|1|[boundary.Draft, boundary.Ready]"),
    "arguments": ("Functions", "FunctionCaller", "boundary.FunctionCallerKt", "binary.arguments|[join[parts], keep[value]]"),
    "diagnostics": ("Diagnostics", None, "kotlinx.reflect.lite.foreign.DiagnosticsKt", "diagnostic.values|15"),
    "portable-factories": ("PortableFactories", None, "boundary.PortableFactoriesKt",
                           "portable.factories|[Starter, Plain, Unique]|0|service-1|service-2|2"),
    "portable-binary": ("PortablePublisher", None, "boundary.PortableReaderKt",
                        "portable.binary|[SourceSignal, BinarySignal, HiddenSignal, PublicSignal]|[PublicSignal]|"
                        "[Published, Alternate]|[Published, Alternate]|[Published, CompanionEntry]|"
                        "[Any, Number, Serializable, Striped64]|[jdk.internal.ValueBased]|default|[OptionalLong, CompanionEntry]"),
    "portable": ("Local", None, "boundary.LocalKt", "portable.local|[]"),
    "portable-views": ("PortableViews", None, "boundary.PortableViewsKt",
                       "portable.views|[Edit, Plain, Nested]|[Edit, Plain, Nested]|[Edit, Idle]|[Edit, Idle]"),
    "js": ("PortableJs", None, "node", "portable.js|1|1|[Child]|[Child]"),
    "lite-shadow": ("LiteShadow", None, "kotlinx.reflect.lite.jvm.LiteShadowKt", "lite.shadow|true|true|1"),
    "lite-owners": ("LiteOwners", None, "kotlinx.reflect.lite.jvm.LiteOwnersKt", "owners|true|true|2"),
    "lite": ("Lite", None, "boundary.LiteKt", "lite.literal|false|1"),
    "foreign-defaults": ("ForeignReaders", None, "boundary.ForeignReadersKt",
                         "foreign.readers|foreign.Secret|int|java.lang.String|[foreign.Secret]|[long]"),
    "nested-defaults": ("ForeignReaders", None, "boundary.ForeignReadersKt",
                        "foreign.readers|foreign.Vault$Secret|int|java.lang.String|[foreign.Vault$Secret]|[long]"),
    "jvm-factories": ("JavaFactories", None, "boundary.JavaFactoriesKt",
                      "jvm.factories|start|finish|true|1|17|23|[visible]|mixed|rejected"),
    "replacement": ("Retained", None, "boundary.RetainedKt", "replacement.rows|current|[current]|[current]|[current]|1"),
    "origin-queries": ("OriginQueries", None, "boundary.OriginQueriesKt",
                       "source.members|[code=7]|[token=ok, value=13]|[label=test, remote=remote]|[label=self]|[remote=remote]"),
    "derivations": ("Derivations", None, "boundary.DerivationsKt",
                    "derivations.links|[group, item, remote]|[item]|[item]|[item]|[equals, hashCode, run, toString]|[group, remote]"),
    "compatibility": ("Compatibility", None, "boundary.CompatibilityKt",
                      "compatibility.links|true|true|true|true|true|[PUBLIC, INTERNAL, PROTECTED, PRIVATE]"),
    "columns": ("Columns", None, "reader.ColumnQueriesKt", "columns.axes|"
                "[[Lboundary.Item;, [[Lboundary.Internal$Entry;]|[[Lboundary.Item;, [[Lboundary.Internal$Entry;]|"
                "[[I, [Lboundary.Internal$Entry;]"),
    "facades": ("Facades", None, "boundary.FacadesKt",
                "lite.facades|[main, names, revision]|[moduleRoute, privateRoute, publicRoute]|[main, names, publicRoute]"),
    "serialization": ("Serializable", None, "boundary.SerializableKt",
                      "serialization.parameters|[[INSTANCE, VALUE, VALUE, VALUE]]"),
    "literals": ("Literals", None, "boundary.LiteralsKt", "literal.metadata|[Named, Nested]|Named|[written]|[mutable]"),
    "hidden": ("Owner", None, "boundary.LookupKt", "binary.private|[Entry, hidden, visible]|visible|1|Entry:item"),
    "local-rows": ("LocalRows", None, "boundary.LocalRowsKt", "source.parent-rows|[0, 4, 4]|[0, 1, 1]|1|true"),
    "parent-rows": ("RowOrigins", None, "boundary.RowQueriesKt",
                    "binary.parent-rows|[0, 0]|[0, 3, 4, 1]|[4, 1, 4, 1, 4, 1]"),
    "inherited": ("Inherited", None, "boundary.InheritedKt", "binary.inherited|[remote]"),
}
PROFILES["related-indexed"] = PROFILES["related"]
PROFILES["market-local"] = PROFILES["market-refresh"]
PROFILES["creation-full"] = PROFILES["creation"]
PROFILES["indexed-layout"] = PROFILES["binary-layout"]
PROFILES["published-defaults"] = ("NestedDefaults", *PROFILES["nested-defaults"][1:])
PROFILE_NAMES = PROFILES.keys() | {"suite"}
ADDITIONAL_SOURCES = {"outer": OUTER, "module": FIXTURES / "ModuleTypes.kt", "facades": FIXTURES / "Exports.kt"}
ADDITIONAL_SOURCES["binary-arguments"] = BINARY_ARGUMENTS / "Query.kt"
ADDITIONAL_SOURCES["origin-queries"] = ROOT / "integration/operations/Model.kt"
ADDITIONAL_SOURCES["publish-order"] = FIXTURES / "Publication.kt"
ADDITIONAL_SOURCES["facade-keys"] = FIXTURES / "Delivery.kt"
ADDITIONAL_SOURCES["source-keys"] = FIXTURES / "Messages.kt"
ADDITIONAL_SOURCES["market-local"] = FIXTURES / "CurrentPolicy.kt"
PORTABLE_READERS = {
    "portable-binary": "PortableReader", "portable-filter": "StockReader", "portable-parents": "AdderReader",
}
for profile in (*PORTABLE_READERS, "portable-tags"):
    ADDITIONAL_SOURCES[profile] = ROOT / "portable/catalog/src/jvmMain/kotlin/JvmTokens.kt"
PORTABLE_PROFILES = {"portable", "catalog", "portable-views", *PORTABLE_READERS, "portable-factories", "portable-tags",
                     "portable-choice"}
LITE_PROFILES = {"lite", "lite-shadow", "facades", "lite-owners", "lite-parents"}
ADAPTER_PROFILES = LITE_PROFILES | {"serialization"}
UNINDEXED = {"hidden": "Lookup", "private-table": "PrivateQueries", "binary-slots": "SlotQueries",
             "freight": "FreightQueries",
             "columns": "ColumnQueries", "message-formats": "MessageQueries", "pickup": "PickupReader"}
REPLACEMENTS = {
    "market-refresh": "CurrentPolicy",
    "invoice-defaults": "CurrentInvoice",
    "hub-upgrade": "CurrentHubs",
    "live-policy": "CurrentPolicy",
    "route-contract": "CurrentPolicy",
    "schema-update": "UpdatedHeader",
    "release-marks": "ReleaseMarks",
    "release-parents": "PublishedDirectory",
    "published-types": "PublishedDirectory",
}
DEPENDENCY_READERS = {"published-defaults": "ForeignReaders"}
FOLLOW_UP = {**UNINDEXED, **REPLACEMENTS, **DEPENDENCY_READERS, "stored": "StoredQueries", "creator-rows": "CreatorQueries",
             "chart-labels": "ChartLabels",
             "replacement": "Replacement", **PORTABLE_READERS, "portable-tags": "TagReader"}
INCLUDES = {name: "boundary.Sentinel" for name in (
    *UNINDEXED, "literals", "links", "spelling", "integral-text", "compatibility", "channels",
)}
INCLUDES["exact-lookup"] = "boundary.Table"
INCLUDES["packet-edges"] = "boundary.Sentinel"
INCLUDES["published-defaults"] = "boundary.*"
INCLUDES["settings"] = "|".join("boundary." + name for name in (
    "title", "priority", "label", "publish",
))
INCLUDES["factory-keys"] = "boundary.Sentinel"
INCLUDES["unindexed-members"] = "boundary.Sentinel"
INCLUDES["job-index"] = "boundary.Sentinel"
INCLUDES["marker-edges"] = "|".join("boundary." + name for name in (
    "Service", "Basic", "Internal", "Combined", "Methods", "Properties", "Layered",
))
INCLUDES["detached-rows"] = "|".join("boundary." + name for name in (
    "Catalog", "Service", "Shutdown", "Form", "Display", "Editor",
))
INCLUDES["internal-paths"] = "boundary.Published|boundary.Own|boundary.Mutable|boundary.Shadow|boundary.Leaf"
INCLUDES["scope"] = "|".join("boundary." + name for name in (
    "Parent", "Tag", "Uses", "Holder", "Branch", "Nodes.*", "Selected", "Lists", "included", "limited", "delegated", "indexed",
))
INCLUDES["parent-rows"] = "|".join("boundary." + name for name in (
    "Methods", "Properties", "Included", "Complete", "MethodRelay", "PropertyRelay", "MethodLeaf", "PropertyLeaf",
))
PARTIAL = {*UNINDEXED, *DEPENDENCY_READERS, "factory-keys", "stored", "parent-rows", "local-rows", "foreign-defaults",
           "jvm-factories", "derivations", "packet-edges", "job-index", "route-order",
           "compatibility", "parent-shapes", "dsl-owners", "class-queries", "bindings", "migration", "owned", "inherited",
           "revoked-defaults", "product", "dispatch-views", "mixer", "projected-keys",
           "creation-full", "rejections", "restricted", "reified", "exact-lookup", "origin-queries", "detached-rows",
           "marker-edges", "unindexed-members", "creator-rows", "nested-defaults", "feature-flags", "shelf-views", "channels"}
LIBRARIES = {"inherited": TOOLS / "Library.kt", "creation": FIXTURES / "BinaryConstructors.kt"}
for profile in PORTABLE_READERS:
    LIBRARIES[profile] = FIXTURES / "CompileOnlyMarker.kt"
LIBRARIES["internal-paths"] = BINARY_MEMBERS / "InternalParent.kt"
LIBRARIES["menu-registry"] = LIBRARIES["internal-paths"]
LIBRARIES["java-arrays"] = BINARY_MEMBERS / "KotlinArrays.kt"
LIBRARIES["projection-views"] = BINARY_MEMBERS / "ProjectionParent.kt"
LIBRARIES["raw-types"] = BINARY_MEMBERS / "RawParent.java"
LIBRARIES["supplier-types"] = FIXTURES / "Suppliers.java"
JAVA_LIBRARIES = {"internal-paths": BINARY_MEMBERS / "InternalPaths.java",
                  "menu-registry": BINARY_MEMBERS / "InternalPaths.java",
                  "java-arrays": BINARY_MEMBERS / "ArrayParent.java"}
for profile in ("platform-types", "kotlin-relays", "text-relays", "java-bounds"):
    LIBRARIES[profile] = LIBRARIES["java-arrays"]
    JAVA_LIBRARIES[profile] = JAVA_LIBRARIES["java-arrays"]
LIBRARIES["handles"] = FIXTURES / "NamedRoutes.kt"
LIBRARIES["masks"] = FIXTURES / "MaskLibrary.kt"
LIBRARIES["creation-full"] = LIBRARIES["creation"]
LIBRARIES["jvm-factories"] = LIBRARIES["creation"]
LIBRARIES["rejections"] = LIBRARIES["creation"]
LIBRARIES["factory-keys"] = LIBRARIES["creation"]
LIBRARIES["links"] = LIBRARIES["inherited"]
LIBRARIES["compatibility"] = LIBRARIES["inherited"]
LIBRARIES["derivations"] = LIBRARIES["inherited"]
LIBRARIES["origin-queries"] = LIBRARIES["inherited"]
LIBRARIES["feature-flags"] = LIBRARIES["inherited"]
LIBRARIES["replacement"] = LIBRARIES["inherited"]
LIBRARIES["live-policy"] = FIXTURES / "InitialPolicy.kt"
LIBRARIES["route-contract"] = LIBRARIES["live-policy"]
LIBRARIES["market-refresh"] = LIBRARIES["live-policy"]
LIBRARIES["schema-update"] = FIXTURES / "InitialHeader.kt"
LIBRARIES["hub-upgrade"] = FIXTURES / "InitialHubs.kt"
LIBRARIES["invoice-defaults"] = FIXTURES / "InitialInvoice.kt"
LIBRARIES["release-marks"] = FIXTURES / "InitialMarks.kt"
LIBRARIES["release-parents"] = FIXTURES / "InitialDirectory.kt"
LIBRARIES["published-types"] = LIBRARIES["release-parents"]
LIBRARIES["foreign-defaults"] = FIXTURES / "ForeignDefaults.kt"
LIBRARIES["nested-defaults"] = FIXTURES / "NestedDefaults.kt"
LIBRARIES["binary-layout"] = FIXTURES / "BinaryLayout.kt"
LIBRARIES["indexed-layout"] = LIBRARIES["binary-layout"]
INDEXED_LIBRARIES = {"invoice-defaults", "hub-upgrade", "indexed-layout", "internal-paths", "java-arrays", "platform-types",
                     "menu-registry",
                     "projection-views", "kotlin-relays", "text-relays", "java-bounds", "schema-update", "release-marks",
                     "release-parents", "published-types"}
OWNER_PROFILES = ("method-owners", "method-parameters")
for profile in OWNER_PROFILES:
    LIBRARIES[profile] = FIXTURES / "MethodParents.kt"
LIBRARIES["extension-annotations"] = FIXTURES / "AnnotatedExtensions.kt"
LIBRARIES["archived-annotations"] = FIXTURES / "ArchivedContract.kt"
LIBRARIES["offer-page"] = FIXTURES / "JvmOrder.kt"
LIBRARIES["flag-board"] = FIXTURES / "TraceFlags.kt"
LIBRARIES["transfers"] = FIXTURES / "Transfers.kt"
LIBRARIES["access-grants"] = FIXTURES / "PublishedDirectory.kt"
LIBRARIES["binary-arguments"] = BINARY_ARGUMENTS / "Inherited.kt"
LIBRARIES["binary-labels"] = FIXTURES / "ColumnLabels.kt"
LIBRARIES["column-labels"] = LIBRARIES["binary-labels"]
LIBRARIES["binary-arrays"] = FIXTURES / "BinaryArrays.kt"
LIBRARIES["numeric-slots"] = BINARY_MEMBERS / "PlatformNumbers.java"


def units(name):
    if name in history.NAMES:
        return list(history.PHASES)
    source = PROFILES[name][0]
    if name == "parent-rows":
        return [source, "RowChildren", "RowQueries"]
    return [source, FOLLOW_UP[name]] if name in FOLLOW_UP else [source]


def module_paths(name, root):
    # K2 treats an earlier output under the destination as part of this module.
    # Separate sibling directories force the consumer to rely on published metadata.
    if name in REPLACEMENTS:
        return root / "caller", root / "replacement"
    if name in DEPENDENCY_READERS or name == "portable-tags":
        return root / "lib", root / "client"
    return root, root


def dependencies(root, name):
    # K2 writes a JAR when the destination ends in .jar. Keep the directory control as well.
    if name == "archived-annotations":
        return [root / (LIBRARIES[name].stem + "-external.jar")]
    suffix = "-indexed" if name in INDEXED_LIBRARIES else "-external"
    return [root / (LIBRARIES[name].stem + suffix)] if name in LIBRARIES else []


def partition_source():
    # Cross the 96 declarations per provider limit with all three declaration kinds.
    header = "package boundary\nclass First\nclass Last\nval flag = true\n"
    return header + "".join(f"fun entry{i}() = {i}\n" for i in range(97))


def payload_source():
    # Separate the cost of one large array from the combined cost of two smaller arguments.
    def numbers(start, end):
        return ",".join(map(str, range(start, end)))
    annotations = (f"@Series({numbers(0, 1025)})\n"
                   f"@Halves([{numbers(0, 512)}], [{numbers(512, 1025)}])\n")
    return ((FIXTURES / "Payload.kt").read_text() + "\n" + annotations +
            "class Chunk {\nfun first() = 1\n" + annotations + "fun middle() = 2\nfun tail() = 3\n}\n")


def matrix_source():
    # Eight parameters with 64 nested array types cross the 1,024-token signature boundary.
    variables = ", ".join(f"T{i}" for i in range(64))
    arguments = ", ".join(["Array<Int>", "Array<String?>"] * 32)
    return ((FIXTURES / "MatrixQueries.kt").read_text() + f"\nclass Matrix<{variables}>\n"
            f"typealias Shape = Matrix<{arguments}>\n")


def chart_source():
    # Each array fits on its own. The complete annotation list spans multiple batches.
    left = ",".join(map(str, range(540)))
    right = ",".join(map(str, range(540, 1080)))
    return ((FIXTURES / "ChartTables.kt").read_text() + "\n"
            f"@Start([{left}])\n@Axis\n@End([{right}])\nclass Chart\n")


GENERATORS = {"Parts": partition_source, "Payload": payload_source, "MatrixQueries": matrix_source,
              "ChartTables": chart_source}


def source_hashes(extra=()):
    runner = ROOT / "integration"
    files = {ADAPTER, SERVICE, CATALOG, binary_arguments.ARRAYS, runner / "binary_arguments.py", *ADDITIONAL_SOURCES.values(), *LIBRARIES.values(),
             *FIXTURES.glob("*.kt"), *JAVA_LIBRARIES.values(), *history.SOURCES.values(), runner / "compiler_profile_history.py", *extra}
    for name in ("audit", "profile_inputs", "profile_diagnostics", "observability"):
        files.add(runner / f"compiler_{name}.py")
    return {p.relative_to(ROOT).as_posix(): file_hash(p) for p in sorted(files)}


def member_contract(observed, version):
    """F14 only affects the discovered entries getter. Never normalize another changed signature."""
    visibility = {"2.4.21": "PUBLIC", "2.5.0": "INTERNAL"}.get(version)
    if not visibility:
        raise ValueError("Missing Kotlin version for member-contract")
    fields = observed.split("|")[1:]
    for name, field in zip(_MEMBER_FIELDS, fields, strict=True):
        label, _, value = field.partition("=")
        collection = name not in {"type", "primary"}
        if (label != name or not value or name == "type" and value.startswith("<")
                or collection and not (value.startswith("[") and value.endswith("]"))):
            raise SampleError("Malformed member-contract field " + name)
    expected = (f"staticProperties=[<get-entries>[]:EnumEntries<Phase>:{visibility}/final, "
                "entries[]:EnumEntries<Phase>:PUBLIC/final]")
    if fields[-1] == expected:
        return observed.rpartition("|")[0] + "|staticProperties=matches target"
    return observed


def projection_views(observed, version):
    """Keep each unexpected signature intact, including input/return disagreements and method bounds."""
    declared = "+,+,+,+++,-,+,++,,:"
    substituted = "=,+,+,+==,=,=,=+,,:"
    expected = {
        "2.4.21": f"projection.views|{declared}|{substituted}|{substituted}|=+,++,++,++==+,=+,=+,=++,+,:=|=:=",
        "2.5.0": f"projection.views|{declared}|{declared}|{declared}|++,++,++,+++++,-+,++,+++,+,:+|+:-",
    }
    if version not in expected:
        raise ValueError("Missing Kotlin version for projection-views")
    fields = observed.split("|")
    labels = PROFILES["projection-views"][-1].split("|")
    reference = expected[version].split("|")
    return "|".join(label if actual == wanted else "unexpected " + actual
                    for actual, wanted, label in zip(fields, reference, labels, strict=True))


def owner_dispatch(observed, version):
    """Match only the exact Full result for this compiler line. Preserve every unexpected field."""
    if not version:
        raise ValueError("Missing Kotlin version for method-owners")
    prefix, _, dispatch = observed.rpartition("|")
    store = "var:store/read,var:store/read"
    view = "val:view/read,val:-/-"
    protocol = ("interface-only,-,interface/-,-,interface-value/"
                "-,interface-property/-,interface-read/-,interface-write/-,interface-value")
    deferred = ("interface-only,-,abstract/-,-,abstract-value/"
                "-,interface-property/-,abstract-read/-,abstract-write/-,abstract-value")
    expected = {
        "2.4": f"F,F,O,F,O,F,O,F,O/{protocol}/{store};{store};{store};{store}/{protocol};{protocol}",
        "2.5": "F,F,O,A,A,A,A,A,A/-,-,class/-,class-value,class-value/"
               f"-,interface-property/-,class-read/-,class-write/-,class-value/{view};{view};{store};"
               f"val:projection/read,val:-/-/{deferred};{deferred}",
    }[version.rpartition(".")[0]]
    return prefix + "|" + ("matches target dispatch" if dispatch == expected else "unexpected " + dispatch)
