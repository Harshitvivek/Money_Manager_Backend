package com.moneymanager.auth.service;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class PhoneNumberService {
    private final PhoneNumberUtil util = PhoneNumberUtil.getInstance();
    private final String defaultRegion;

    public PhoneNumberService(@Value("${app.phone.default-region:ZZ}") String defaultRegion) {
        this.defaultRegion = defaultRegion;
    }

    public String normalize(String mobileNumber) {
        try {
            PhoneNumber number = util.parse(mobileNumber, defaultRegion);
            PhoneNumberUtil.PhoneNumberType type = util.getNumberType(number);
            if (!util.isValidNumber(number) || (type != PhoneNumberUtil.PhoneNumberType.MOBILE
                    && type != PhoneNumberUtil.PhoneNumberType.FIXED_LINE_OR_MOBILE)) {
                throw invalid();
            }
            return util.format(number, PhoneNumberUtil.PhoneNumberFormat.E164);
        } catch (NumberParseException | NullPointerException exception) {
            throw invalid();
        }
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.MOBILE_NUMBER_INVALID, "Invalid mobile number");
    }
}