package eu.mihosoft.vmftest.complex.supplier.vmfmodel;

import eu.mihosoft.vmf.core.Annotation;
import eu.mihosoft.vmf.core.ExternalType;

@ExternalType(pkgName = "java.util")
@Annotation(key = "vmf:csharp:external-type", value = "Eu.Mihosoft.Vmftest.Complex.Supplier.JavaDate")
@Annotation(key = "vmf:typescript:external-type", value = "Date")
@Annotation(key = "vmf:python:external-type", value = "datetime")
@Annotation(key = "vmf:python:external-module", value = "datetime")
interface Date { }
