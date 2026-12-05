package bench.pb

import bench.mqtt.Text

fun bcOrder(
    i: Int,
    text: Text,
): BcOrder {
    val ascii = text == Text.ASCII
    return BcOrder(
        id = 1_000_000_000L + i,
        flags = 0x5A5A,
        status = 1 + i % 5,
        createdMs = 1_733_000_000_000L + i,
        customer = if (ascii) "Alice Smith-Jones" else "张伟·李娜·王芳",
        shipTo = BcAddress(if (ascii) "1234 Market Street" else "千代田一丁目一番", if (ascii) "San Francisco" else "東京都千代田区", 94103u),
        items =
            List(3) { j ->
                BcItem(
                    sku = 10_000 + j,
                    qty = (j + 1).toUInt(),
                    priceMicros = if (j == 1) -1_250_000L else 9_990_000L + j,
                    name = if (ascii) "Widget model $j" else "小部件型号$j",
                )
            },
        tags = listOf(BcTag(1u), BcTag(300u), BcTag(70_000u), BcTag(5u)),
    )
}

fun BcOrder.toFull(): bench.pb.full.Order =
    bench.pb.full.Order
        .newBuilder()
        .setId(id)
        .setFlags(flags)
        .setStatus(status)
        .setCreatedMs(createdMs)
        .setCustomer(customer)
        .setShipTo(
            bench.pb.full.Address
                .newBuilder()
                .setStreet(shipTo.street)
                .setCity(shipTo.city)
                .setZip(shipTo.zip.toInt()),
        ).addAllItems(
            items.map {
                bench.pb.full.Item
                    .newBuilder()
                    .setSku(it.sku)
                    .setQty(it.qty.toInt())
                    .setPriceMicros(it.priceMicros)
                    .setName(it.name)
                    .build()
            },
        ).addAllTags(tags.map { it.v.toInt() })
        .build()

fun BcOrder.toLite(): bench.pb.lite.Order =
    bench.pb.lite.Order
        .newBuilder()
        .setId(id)
        .setFlags(flags)
        .setStatus(status)
        .setCreatedMs(createdMs)
        .setCustomer(customer)
        .setShipTo(
            bench.pb.lite.Address
                .newBuilder()
                .setStreet(shipTo.street)
                .setCity(shipTo.city)
                .setZip(shipTo.zip.toInt()),
        ).addAllItems(
            items.map {
                bench.pb.lite.Item
                    .newBuilder()
                    .setSku(it.sku)
                    .setQty(it.qty.toInt())
                    .setPriceMicros(it.priceMicros)
                    .setName(it.name)
                    .build()
            },
        ).addAllTags(tags.map { it.v.toInt() })
        .build()

fun BcOrder.toWire(): bench.pb.wire.Order =
    bench.pb.wire.Order(
        id = id,
        flags = flags,
        status = status,
        created_ms = createdMs,
        customer = customer,
        ship_to = bench.pb.wire.Address(shipTo.street, shipTo.city, shipTo.zip.toInt()),
        items = items.map { bench.pb.wire.Item(it.sku, it.qty.toInt(), it.priceMicros, it.name) },
        tags = tags.map { it.v.toInt() },
    )

fun BcOrder.toKx(): KpOrder =
    KpOrder(
        id,
        flags,
        status,
        createdMs,
        customer,
        KpAddress(shipTo.street, shipTo.city, shipTo.zip.toInt()),
        items.map { KpItem(it.sku, it.qty.toInt(), it.priceMicros, it.name) },
        tags.map { it.v.toInt() },
    )
