import api from "../api";
import type { AvailabilityEstimate } from "../types/availability";
import type {
  CatalogSearchResponse,
  CatalogSortField,
  SearchSuggestionsResponse,
} from "../types/search";

/**
 * Type matches backend ProductRuleType. UI may key off the value to swap iconography
 * but should treat unknown values defensively.
 */
export type PromotionRuleType =
  | "PERCENTAGE_OFF"
  | "FIXED_OFF"
  | "BOGO"
  | "TIERED_PRICE"
  | "FREE_SHIPPING";

/**
 * Lightweight in-window promotion summary attached to product responses.
 * Order/cart pricing is authoritative and runs server-side — this is for badge/strikethrough UI only.
 */
export interface ActivePromotionSummary {
  id: string;
  ruleType: PromotionRuleType;
  percentOff: number | null;
  amountOff: number | null;
  endDate: string | null;
}

/** A purchasable variant of a catalog product, as `ProductVariantResponse` sends it. */
export interface CatalogVariant {
  id: string;
  sku: string | null;
  price: number;
  compareAtPrice: number | null;
  stock: number | null;
  lowStockThreshold: number | null;
  purchasable: boolean;
  backorderEnabled?: boolean;
  preorderEnabled: boolean;
  preorderExpectedDate: string | null;
  option1: string | null;
  option2: string | null;
  option3: string | null;
  variantTitle: string | null;
  displayOrder: number;
}

export interface CatalogProduct {
  id: string;
  companyId: string;
  marketplaceId: string;
  vendorId: string | null;
  vendorName: string | null;
  vendorTier: string | null;
  name: string;
  description: string | null;
  sku: string | null;
  price: number;
  compareAtPrice: number | null;
  currency: string;
  category: string | null;
  brand: string | null;
  tags: string | null;
  thumbnailUrl: string | null;
  images: { id: string; imageUrl: string; displayOrder: number }[];
  variants: CatalogVariant[];
  stock: number | null;
  status: string;
  featured: boolean;
  purchasable: boolean;
  /** False for products hidden from browse/search (still buyable by direct link). */
  listed: boolean;
  /** True only while the company also accepts pre-orders, as order creation requires. */
  preorderEnabled: boolean;
  preorderExpectedDate: string | null;
  /** May be ordered beyond its stock, so it stays buyable when sold out. */
  backorderEnabled?: boolean;
  createdAt: string;
  updatedAt: string;
  activePromotion: ActivePromotionSummary | null;
}

/** One recommendation from `GET …/catalog/products/{id}/similar`. */
export interface SimilarProduct {
  id: string;
  name: string;
  sku: string | null;
  thumbnailUrl: string | null;
  price: number;
  compareAtPrice: number | null;
  currency: string | null;
  category: string | null;
  brand: string | null;
  avgRating: number | null;
  reviewCount: number | null;
  source: string;
  matchReasons: string[];
}

export interface VendorStorefront {
  vendorId: string;
  marketplaceId: string;
  vendorCompanyName: string;
  vendorDescription: string | null;
  vendorLogoUrl: string | null;
  vendorTier: string;
  vendorStatus: string;
  featuredProducts: CatalogProduct[];
  totalListedProducts: number;
}

export interface CatalogPagedResponse {
  items: CatalogProduct[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
  hasPrevious: boolean;
}

export interface CatalogSearchParams {
  q?: string;
  category?: string;
  brand?: string;
  minPrice?: number;
  maxPrice?: number;
  featured?: boolean;
  vendorId?: string;
  page?: number;
  size?: number;
  sort?: CatalogSortField;
  direction?: "asc" | "desc";
  /** Only products that can be bought now. */
  inStock?: boolean;
}

export type AdminProductStatus =
  | "DRAFT"
  | "ACTIVE"
  | "SCHEDULED"
  | "INACTIVE"
  | "DISCONTINUED"
  | "ARCHIVED";

/**
 * Admin/vendor view of a product. Shape mirrors backend ProductResponse, which is a
 * superset of the customer-facing CatalogProduct. Admin pages can edit fields that the
 * customer-facing endpoints don't surface (e.g. {@link AdminProduct.status}).
 */
export interface AdminProduct {
  id: string;
  companyId: string;
  name: string;
  description: string | null;
  sku: string | null;
  price: number;
  compareAtPrice: number | null;
  currency: string;
  category: string | null;
  brand: string | null;
  tags: string | null;
  thumbnailUrl: string | null;
  stock: number | null;
  status: AdminProductStatus;
  scheduledPublishAt: string | null;
  publishedAt: string | null;
  featured: boolean;
  purchasable: boolean;
  listed: boolean;
  preorderEnabled: boolean;
  preorderExpectedDate: string | null;
  boostWeight: number | null;
  pinnedUntil: string | null;
  pinnedRank: number | null;
  createdAt: string;
  updatedAt: string;
  activePromotion: ActivePromotionSummary | null;
}

export interface AdminProductsPage {
  items: AdminProduct[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
  hasPrevious: boolean;
}

export interface AdminProductWritePayload {
  name: string;
  description?: string | null;
  sku?: string | null;
  price: number;
  compareAtPrice?: number | null;
  currency?: string;
  category?: string | null;
  brand?: string | null;
  tags?: string | null;
  thumbnailUrl?: string | null;
  stock?: number | null;
  status?: AdminProductStatus;
  /** ISO 8601 instant. Required when status is SCHEDULED. */
  scheduledPublishAt?: string | null;
  featured?: boolean;
  purchasable?: boolean;
  listed?: boolean;
  preorderEnabled?: boolean;
  /** ISO 8601 instant. Set to indicate when preordered items are expected. */
  preorderExpectedDate?: string | null;
  /** Merchandising: pin/boost. Sent as null to clear. */
  boostWeight?: number | null;
  pinnedUntil?: string | null;
  pinnedRank?: number | null;
}

/**
 * Body for {@code PATCH /companies/{cId}/products/{pId}/merchandising}.
 * All fields are nullable — sending null clears the value.
 */
export interface UpdateProductMerchandisingPayload {
  boostWeight: number | null;
  pinnedUntil: string | null;
  pinnedRank: number | null;
}

export interface AdminListParams {
  q?: string;
  status?: AdminProductStatus;
  page?: number;
  size?: number;
  sort?: string;
  direction?: "asc" | "desc";
}

export type ProductHistoryKind = "FIELD_CHANGE" | "INVENTORY_ADJUSTMENT";
export type ProductHistorySource = "USER" | "SYSTEM" | "REVERT";
export type ProductHistoryChangeType = "CREATED" | "UPDATED" | "DELETED";

/**
 * Unified product timeline entry. Field-change rows populate {@code fieldName / oldValue / newValue};
 * inventory rows populate {@code delta / previousStock / newStock / reason}. Discriminate on {@code kind}.
 */
export type CompanyRole = "OWNER" | "MANAGER" | "EMPLOYEE";

export interface ProductHistoryEntry {
  kind: ProductHistoryKind;
  id: string;
  productId: string;
  variantId: string | null;
  actorUserId: string | null;
  actorRole: CompanyRole | null;
  occurredAt: string;
  fieldName: string | null;
  oldValue: string | null;
  newValue: string | null;
  changeType: ProductHistoryChangeType | null;
  source: ProductHistorySource | null;
  revertedFromLogId: string | null;
  delta: number | null;
  previousStock: number | null;
  newStock: number | null;
  reason: string | null;
  note: string | null;
  orderId: string | null;
}

export interface ProductHistoryPage {
  items: ProductHistoryEntry[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
  hasPrevious: boolean;
}

export interface RevertProductChangesPayload {
  logEntryIds: string[];
  expectedVersion?: number | null;
}

export interface AdminProductImage {
  id: string;
  imageUrl: string;
  displayOrder: number;
  createdAt: string;
}

export interface AdminProductVariant {
  id: string;
  sku: string | null;
  price: number;
  compareAtPrice: number | null;
  stock: number | null;
  purchasable: boolean;
  option1: string | null;
  option2: string | null;
  option3: string | null;
  displayOrder: number;
  preorderEnabled: boolean;
  preorderExpectedDate: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface AdminProductAttribute {
  id: string;
  name: string;
  value: string;
  displayOrder: number;
}

export interface CreateVariantPayload {
  sku?: string | null;
  price: number;
  compareAtPrice?: number | null;
  stock?: number | null;
  purchasable?: boolean;
  option1?: string | null;
  option2?: string | null;
  option3?: string | null;
  displayOrder?: number;
}

export type UpdateVariantPayload = Partial<CreateVariantPayload>;

export interface BatchUpdateProductsPayload {
  ids: string[];
  status?: Exclude<AdminProductStatus, "SCHEDULED">;
  featured?: boolean;
  listed?: boolean;
  category?: string;
  brand?: string;
}

export interface AdminBundleItem {
  id: string;
  productId: string;
  productName: string;
  variantId: string | null;
  variantSku: string | null;
  variantTitle: string | null;
  quantity: number;
  displayOrder: number;
}

export interface AdminBundle {
  id: string;
  companyId: string;
  name: string;
  description: string | null;
  thumbnailUrl: string | null;
  price: number;
  compareAtPrice: number | null;
  currency: string;
  status: AdminProductStatus;
  listed: boolean;
  preorderEnabled: boolean;
  preorderExpectedDate: string | null;
  items: AdminBundleItem[];
  createdAt: string;
  updatedAt: string;
}

export interface AdminBundlesPage {
  items: AdminBundle[];
  page: number;
  totalPages: number;
  totalElements: number;
  hasNext: boolean;
  hasPrevious: boolean;
}

export interface BatchUpdateBundlesPayload {
  ids: string[];
  status?: Exclude<AdminProductStatus, "SCHEDULED">;
  listed?: boolean;
}

export const adminProductsApi = {
  list: (companyId: string, params: AdminListParams = {}) =>
    api.get<AdminProductsPage>(`/companies/${companyId}/products`, { params }),

  get: (companyId: string, productId: string) =>
    api.get<AdminProduct>(`/companies/${companyId}/products/${productId}`),

  create: (companyId: string, payload: AdminProductWritePayload) =>
    api.post<AdminProduct>(`/companies/${companyId}/products`, payload),

  update: (
    companyId: string,
    productId: string,
    payload: AdminProductWritePayload
  ) =>
    api.patch<AdminProduct>(
      `/companies/${companyId}/products/${productId}`,
      payload
    ),

  remove: (companyId: string, productId: string) =>
    api.delete<void>(`/companies/${companyId}/products/${productId}`),

  getHistory: (
    companyId: string,
    productId: string,
    params: { page?: number; size?: number } = {}
  ) =>
    api.get<ProductHistoryPage>(
      `/companies/${companyId}/products/${productId}/history`,
      { params }
    ),

  revertChanges: (
    companyId: string,
    productId: string,
    payload: RevertProductChangesPayload
  ) =>
    api.post<AdminProduct>(
      `/companies/${companyId}/products/${productId}/revert`,
      payload
    ),

  duplicate: (companyId: string, productId: string) =>
    api.post<AdminProduct>(
      `/companies/${companyId}/products/${productId}/duplicate`
    ),

  batchDelete: (companyId: string, ids: string[]) =>
    api.post<void>(`/companies/${companyId}/products/batch-delete`, { ids }),

  batchUpdate: (companyId: string, payload: BatchUpdateProductsPayload) =>
    api.post<AdminProduct[]>(
      `/companies/${companyId}/products/batch-update`,
      payload
    ),

  getImages: (companyId: string, productId: string) =>
    api.get<AdminProductImage[]>(
      `/companies/${companyId}/products/${productId}/images`
    ),

  addImage: (companyId: string, productId: string, imageUrl: string) =>
    api.post<AdminProductImage>(
      `/companies/${companyId}/products/${productId}/images`,
      { imageUrl }
    ),

  deleteImage: (companyId: string, productId: string, imageId: string) =>
    api.delete<void>(
      `/companies/${companyId}/products/${productId}/images/${imageId}`
    ),

  reorderImages: (companyId: string, productId: string, imageIds: string[]) =>
    api.patch<AdminProductImage[]>(
      `/companies/${companyId}/products/${productId}/images/reorder`,
      { imageIds }
    ),

  getVariants: (companyId: string, productId: string) =>
    api.get<AdminProductVariant[]>(
      `/companies/${companyId}/products/${productId}/variants`
    ),

  createVariant: (
    companyId: string,
    productId: string,
    payload: CreateVariantPayload
  ) =>
    api.post<AdminProductVariant>(
      `/companies/${companyId}/products/${productId}/variants`,
      payload
    ),

  updateVariant: (
    companyId: string,
    productId: string,
    variantId: string,
    payload: UpdateVariantPayload
  ) =>
    api.patch<AdminProductVariant>(
      `/companies/${companyId}/products/${productId}/variants/${variantId}`,
      payload
    ),

  deleteVariant: (companyId: string, productId: string, variantId: string) =>
    api.delete<void>(
      `/companies/${companyId}/products/${productId}/variants/${variantId}`
    ),

  getAttributes: (companyId: string, productId: string) =>
    api.get<AdminProductAttribute[]>(
      `/companies/${companyId}/products/${productId}/attributes`
    ),

  setAttributes: (
    companyId: string,
    productId: string,
    attributes: { name: string; value: string }[]
  ) =>
    api.put<AdminProductAttribute[]>(
      `/companies/${companyId}/products/${productId}/attributes`,
      { attributes }
    ),
};

export const adminBundlesApi = {
  list: (companyId: string, params: AdminListParams = {}) =>
    api.get<AdminBundlesPage>(`/companies/${companyId}/bundles`, { params }),

  remove: (companyId: string, bundleId: string) =>
    api.delete<void>(`/companies/${companyId}/bundles/${bundleId}`),

  batchDelete: (companyId: string, ids: string[]) =>
    api.post<void>(`/companies/${companyId}/bundles/batch-delete`, { ids }),

  batchUpdate: (companyId: string, payload: BatchUpdateBundlesPayload) =>
    api.post<AdminBundle[]>(
      `/companies/${companyId}/bundles/batch-update`,
      payload
    ),
};

export const adminMerchandisingApi = {
  /** Update a product's pin/boost without touching the rest of the catalog fields. */
  update: (
    companyId: string,
    productId: string,
    payload: UpdateProductMerchandisingPayload
  ) =>
    api.patch<AdminProduct>(
      `/companies/${companyId}/products/${productId}/merchandising`,
      payload
    ),
};

export const catalogApi = {
  search: (marketplaceId: string, params: CatalogSearchParams = {}) =>
    api.get<CatalogSearchResponse>(
      `/marketplaces/${marketplaceId}/catalog/products`,
      { params }
    ),

  getSuggestions: (marketplaceId: string, q: string, limit = 8) =>
    api.get<SearchSuggestionsResponse>(
      `/marketplaces/${marketplaceId}/catalog/search/suggestions`,
      { params: { q, limit } }
    ),

  getProduct: (marketplaceId: string, productId: string) =>
    api.get<CatalogProduct>(
      `/marketplaces/${marketplaceId}/catalog/products/${productId}`
    ),

  /** Recommendations for a product page, limited to listings visible on the marketplace. */
  getSimilar: (marketplaceId: string, productId: string, limit = 8) =>
    api.get<SimilarProduct[]>(
      `/marketplaces/${marketplaceId}/catalog/products/${productId}/similar`,
      { params: { limit } }
    ),

  getVendorStorefront: (marketplaceId: string, vendorId: string) =>
    api.get<VendorStorefront>(
      `/marketplaces/${marketplaceId}/catalog/vendors/${vendorId}/storefront`
    ),

  getAvailability: (
    marketplaceId: string,
    productId: string,
    opts: { variantId?: string; lat?: number; lng?: number } = {}
  ) =>
    api.get<AvailabilityEstimate>(
      `/marketplaces/${marketplaceId}/catalog/products/${productId}/availability`,
      { params: opts }
    ),

  /** ES-backed search scoped to a single company's storefront at /c/:id. */
  companyCatalogSearch: (companyId: string, params: CatalogSearchParams = {}) =>
    api.get<CatalogSearchResponse>(`/companies/${companyId}/catalog/search`, {
      params,
    }),

  getCompanySuggestions: (companyId: string, q: string, limit = 8) =>
    api.get<SearchSuggestionsResponse>(
      `/companies/${companyId}/catalog/search/suggestions`,
      { params: { q, limit } }
    ),

  getFeed: (
    marketplaceId: string,
    params: { page?: number; size?: number } = {}
  ) =>
    api.get<CatalogPagedResponse>(
      `/marketplaces/${marketplaceId}/catalog/feed`,
      { params }
    ),
};
