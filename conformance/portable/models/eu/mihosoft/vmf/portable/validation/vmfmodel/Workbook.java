package eu.mihosoft.vmf.portable.validation.vmfmodel;

import eu.mihosoft.vmf.core.Container;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Multiplicity;

// The workbook's atomic edits also cover the minimum sizes declared by its sheets.
interface Workbook {
    @Contains Sheet[] getSheets();
}

interface Sheet {
    @Multiplicity(lower = 1) String[] getColumns();
    @Contains(opposite = "sheet") @Multiplicity(lower = 2) Row[] getRows();
}

interface Row {
    @Container(opposite = "rows") Sheet getSheet();
    String getLabel();
}
