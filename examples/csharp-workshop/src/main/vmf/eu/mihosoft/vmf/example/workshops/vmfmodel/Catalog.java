package eu.mihosoft.vmf.example.workshops.vmfmodel;

import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.InterfaceOnly;
import eu.mihosoft.vmf.core.Multiplicity;
import eu.mihosoft.vmf.core.WireName;

@InterfaceOnly
interface Product {
    String getSku();
}

@WireName("instrument")
interface Instrument extends Product {
}

@WireName("thermometer")
interface Thermometer extends Instrument {
    String getUnit();
}

@InterfaceOnly
interface Shelf<T extends Product> {
    @Contains
    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET)
    @WireName("items")
    T[] getProducts();

    T getFeatured();
}

interface Catalog extends Shelf<Instrument> {
}
