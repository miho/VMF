import { ScalarList, ScalarMap, ScalarSet } from "./collections.js";
import { ContainmentList, ContainmentSet, ReferenceList, ReferenceSet } from "./relationships.js";

/** A key/value pair of an `@Annotation`. Keys starting with "vmf:" are reserved for VMF. */
export interface ModelAnnotation {
    readonly key: string;
    readonly value: string;
}

/** A property of a model type and its annotations in declaration order. */
export interface ModelProperty {
    readonly name: string;
    readonly annotations: readonly ModelAnnotation[];
    /** The values of the annotations with this key, in declaration order. */
    annotationValues(key: string): readonly string[];
}

/**
 * The reflection of a model type: its properties in VMF property order (supertypes first, then by
 * `@PropertyOrder` or alphabetically) and its annotations in declaration order.
 */
export interface ModelType<T extends object = object> {
    /** The qualified name of the model type. */
    readonly name: string;
    /** True for `@Immutable` types, whose objects cannot change after construction. */
    readonly immutable: boolean;
    readonly canInstantiate: boolean;
    /** A fresh instance with the generated defaults and construction hooks. */
    newInstance(): T;
    /** Stage initial values by exact logical property name. */
    newBuilder(): ModelBuilder<T>;
    readonly properties: readonly ModelProperty[];
    readonly annotations: readonly ModelAnnotation[];
    property(name: string): ModelProperty | undefined;
    annotationValues(key: string): readonly string[];
}

export interface ModelBuilder<T extends object = object> {
    with(name: string, value: unknown): this;
    build(): T;
}

/** Annotations as generated: [key, value] pairs. */
export type AnnotationPairs = readonly (readonly [string, string])[];

// eslint-disable-next-line @typescript-eslint/no-unsafe-function-type
type AnyClass = Function;

const declared = new WeakMap<AnyClass, ModelType>();
const lookups = new WeakMap<ModelType, readonly string[]>();
let unwrap: (value: object) => object = value => value;

/**
 * @internal Generated code declares every model class with its reflection data. `keyLookups` names the methods that
 * find entries of keyed containments by key, which read-only views offer too.
 */
export function declareModelType(type: AnyClass, name: string, immutable: boolean, annotations: AnnotationPairs,
                                 properties: readonly (readonly [string, AnnotationPairs])[],
                                 keyLookups: readonly string[] = []): void {
    const propertyList = Object.freeze(properties.map(([propertyName, pairs]) => {
        const propertyAnnotations = annotationList(pairs);
        return Object.freeze({
            name: propertyName,
            annotations: propertyAnnotations,
            annotationValues: (key: string) => valuesOf(propertyAnnotations, key),
        });
    }));
    const typeAnnotations = annotationList(annotations);
    const interfaceOnly = annotations.some(([key]) => key === "vmf:type:interface-only");
    function requireConcrete(): void {
        if (interfaceOnly) throw new TypeError(`Cannot construct ${name}: expected a concrete VMF model type.`);
    }
    function construct(initial: ReadonlyMap<string, unknown>): object {
        if (immutable) return Reflect.construct(type, [Object.fromEntries(initial)]);
        const instance = Reflect.construct(type, []);
        for (const [key, value] of initial) {
            const current = Reflect.get(instance, key);
            if (current instanceof ScalarMap) {
                current.clear();
                current.putAll(value as Iterable<[unknown, unknown]>);
            } else if (current instanceof ScalarList || current instanceof ScalarSet) {
                current.clear();
                current.addAll(value as Iterable<unknown>);
            } else if (current instanceof ContainmentList || current instanceof ContainmentSet
                    || current instanceof ReferenceList || current instanceof ReferenceSet) {
                current.clear();
                for (const item of value as Iterable<object>) current.add(item);
            } else if (!Reflect.set(instance, key, value)) {
                throw new TypeError(`Cannot initialize ${name}.${key}`);
            }
        }
        return instance;
    }
    const modelType: ModelType = Object.freeze({
        name,
        immutable,
        canInstantiate: !interfaceOnly,
        newInstance() {
            requireConcrete();
            return Reflect.construct(type, []);
        },
        newBuilder(): ModelBuilder {
            requireConcrete();
            const inputs = new Map<string, unknown>();
            return {
                with(key, value) {
                    if (!modelType.property(key)) throw new TypeError(`No builder input for ${name}.${key}`);
                    inputs.set(key, value);
                    return this;
                },
                build: () => construct(inputs),
            };
        },
        properties: propertyList,
        annotations: typeAnnotations,
        property: (propertyName: string) => propertyList.find(property => property.name === propertyName),
        annotationValues: (key: string) => valuesOf(typeAnnotations, key),
    });
    declared.set(type, modelType);
    lookups.set(modelType, Object.freeze([...keyLookups]));
}

/** @internal The key lookup methods of a model type, including those of its supertypes. */
export function __vmfLookupsOf(type: ModelType): readonly string[] {
    return lookups.get(type) ?? [];
}

/** @internal Lets read-only views report the type of the object they show. */
export function __vmfUseViews(lookup: (value: object) => object): void {
    unwrap = lookup;
}

/** The reflection of a model class, instance or read-only view. */
export function modelTypeOf<T extends object>(value: abstract new (...args: never[]) => T): ModelType<T>;
export function modelTypeOf(value: object): ModelType;
export function modelTypeOf(value: object): ModelType {
    const type = typeof value === "function" ? declared.get(value) : findModelType(value);
    if (type === undefined) {
        throw new TypeError("Expected a VMF model object.");
    }
    return type;
}

/** @internal The reflection of a model object, or undefined for other values. */
export function findModelType(value: unknown): ModelType | undefined {
    if (typeof value !== "object" || value === null) {
        return undefined;
    }
    const model = unwrap(value);
    return declared.get(Object.getPrototypeOf(model)?.constructor);
}

function annotationList(pairs: AnnotationPairs): readonly ModelAnnotation[] {
    return Object.freeze(pairs.map(([key, value]) => Object.freeze({ key, value })));
}

function valuesOf(annotations: readonly ModelAnnotation[], key: string): readonly string[] {
    return Object.freeze(annotations.filter(annotation => annotation.key === key).map(annotation => annotation.value));
}
